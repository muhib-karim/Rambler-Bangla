#include <jni.h>
#include <android/log.h>
#include "llama.h"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <memory>
#include <mutex>
#include <new>
#include <string>
#include <unordered_map>
#include <unordered_set>
#include <vector>

#define LOG_TAG "RamblerNeuralJNI"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

namespace {

static std::once_flag g_backend_init_once;

struct NeuralEngineHandle {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    llama_sampler * smpl_mixed = nullptr;
    llama_sampler * smpl_bn = nullptr;
    llama_batch_ext * batch = nullptr;
    std::mutex infer_mu;
    std::atomic<bool> closing{false};
    std::atomic<uint64_t> cancel_epoch{0};
    std::atomic<uint64_t> active_epoch{0};
    std::atomic<int64_t> deadline_ms{0};

    ~NeuralEngineHandle() {
        if (batch)      { llama_batch_ext_free(batch); batch = nullptr; }
        if (smpl_bn)    { llama_sampler_free(smpl_bn); smpl_bn = nullptr; }
        if (smpl_mixed) { llama_sampler_free(smpl_mixed); smpl_mixed = nullptr; }
        if (ctx)        { llama_free(ctx); ctx = nullptr; }
        if (model)      { llama_model_free(model); model = nullptr; }
    }
};

// Thread-safe handle registry prevents UAF/double-free across nativeInfer/nativeCancel/nativeFree
static std::mutex g_registry_mu;
static std::unordered_map<jlong, std::shared_ptr<NeuralEngineHandle>> g_registry;
static std::atomic<int64_t> g_next_handle_id{1};

static std::shared_ptr<NeuralEngineHandle> lookup_handle(jlong id) {
    if (id <= 0) return nullptr;
    std::lock_guard<std::mutex> lk(g_registry_mu);
    auto it = g_registry.find(id);
    return (it == g_registry.end()) ? nullptr : it->second;
}

static int64_t now_monotonic_ms() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now().time_since_epoch()
    ).count();
}

static bool abort_callback(void * data) {
    auto * h = static_cast<NeuralEngineHandle *>(data);
    if (!h) return false;
    if (h->closing.load(std::memory_order_acquire)) return true;
    uint64_t act = h->active_epoch.load(std::memory_order_acquire);
    if (act > 0 && h->cancel_epoch.load(std::memory_order_acquire) >= act) return true;
    int64_t dl = h->deadline_ms.load(std::memory_order_relaxed);
    return (dl > 0 && now_monotonic_ms() >= dl);
}

static void quiet_log(ggml_log_level level, const char * text, void * user_data) {
    (void)user_data;
    if (level >= GGML_LOG_LEVEL_ERROR && text) {
        LOGE("%s", text);
    }
}

static bool tokenize_append(
        const llama_vocab * vocab,
        const std::string & text,
        bool add_special,
        bool parse_special,
        std::vector<llama_token> & dst) {
    if (text.empty()) return true;
    int32_t cap = (int32_t)text.size() + 32;
    std::vector<llama_token> toks((size_t)cap);
    int32_t n = llama_tokenize(vocab, text.c_str(), (int32_t)text.size(), toks.data(), cap, add_special, parse_special);
    if (n < 0) {
        int32_t needed = -n;
        if (needed <= 0 || needed > 4096) return false;
        toks.resize((size_t)needed + 8);
        n = llama_tokenize(vocab, text.c_str(), (int32_t)text.size(), toks.data(), (int32_t)toks.size(), add_special, parse_special);
    }
    if (n < 0) return false;
    dst.insert(dst.end(), toks.begin(), toks.begin() + n);
    return true;
}

static std::string detokenize_vec(
        const llama_vocab * vocab,
        const std::vector<llama_token> & toks) {
    if (toks.empty()) return "";
    int32_t cap = (int32_t)toks.size() * 16 + 64;
    std::string out((size_t)cap, '\0');
    int32_t n = llama_detokenize(vocab, toks.data(), (int32_t)toks.size(), &out[0], cap, true, false);
    if (n < 0) {
        int32_t needed = -n;
        if (needed <= 0 || needed > 32768) return "";
        out.resize((size_t)needed + 64);
        n = llama_detokenize(vocab, toks.data(), (int32_t)toks.size(), &out[0], (int32_t)out.size(), true, false);
    }
    if (n < 0) return "";
    out.resize((size_t)n);
    return out;
}

static bool decode_utf8_cp(const char * s, size_t len, size_t & i, uint32_t & cp) {
    unsigned char c = (unsigned char)s[i];
    if (c < 0x80) { cp = c; i += 1; return true; }
    if ((c & 0xE0) == 0xC0 && i + 1 < len) {
        cp = ((uint32_t)(c & 0x1F) << 6) | ((unsigned char)s[i + 1] & 0x3F);
        i += 2; return true;
    }
    if ((c & 0xF0) == 0xE0 && i + 2 < len) {
        cp = ((uint32_t)(c & 0x0F) << 12) | (((unsigned char)s[i + 1] & 0x3F) << 6) | ((unsigned char)s[i + 2] & 0x3F);
        i += 3; return true;
    }
    if ((c & 0xF8) == 0xF0 && i + 3 < len) {
        cp = ((uint32_t)(c & 0x07) << 18) | (((unsigned char)s[i + 1] & 0x3F) << 12) | (((unsigned char)s[i + 2] & 0x3F) << 6) | ((unsigned char)s[i + 3] & 0x3F);
        i += 4; return true;
    }
    cp = c; i += 1; return false;
}

static bool is_allowed_bn_piece(const char * text) {
    if (!text || !text[0]) return true;
    size_t len = std::strlen(text);
    size_t i = 0;
    while (i < len) {
        uint32_t cp = 0;
        if (!decode_utf8_cp(text, len, i, cp)) return false;
        if (cp < 0x80) {
            if ((cp >= 'A' && cp <= 'Z') || (cp >= 'a' && cp <= 'z')) return false;
            continue;
        }
        if (cp == 0x2581) continue; // SentencePiece leading space
        if (cp >= 0x0980 && cp <= 0x09FF) continue; // Bengali block
        if (cp == 0x0964 || cp == 0x0965) continue; // Devanagari dari / double dari
        if (cp == 0x200C || cp == 0x200D) continue; // ZWNJ / ZWJ
        if (cp >= 0x2010 && cp <= 0x2026) continue; // dashes, curly quotes, ellipsis
        return false;
    }
    return true;
}

static llama_sampler * build_bn_only_sampler(const llama_vocab * vocab) {
    std::unordered_set<llama_token> keep;
    std::vector<llama_token> probeToks;
    tokenize_append(vocab, "__P0__ __P1__ __P2__ __P0__-এ __P1__-এর __P2__।", false, false, probeToks);
    tokenize_append(vocab, " __P0__ __P1__ __P2__", false, false, probeToks);
    for (llama_token t : probeToks) keep.insert(t);

    const int32_t n_vocab = llama_vocab_n_tokens(vocab);
    std::vector<llama_logit_bias> biases;
    biases.reserve((size_t)n_vocab);
    for (llama_token t = 0; t < n_vocab; ++t) {
        if (keep.count(t) || llama_vocab_is_eog(vocab, t)) continue;
        const int attr = (int)llama_vocab_get_attr(vocab, t);
        if (attr & (LLAMA_TOKEN_ATTR_CONTROL | LLAMA_TOKEN_ATTR_BYTE | LLAMA_TOKEN_ATTR_UNDEFINED | LLAMA_TOKEN_ATTR_UNUSED)) {
            continue;
        }
        const char * txt = llama_vocab_get_text(vocab, t);
        if (!is_allowed_bn_piece(txt)) {
            biases.push_back({t, -INFINITY});
        }
    }
    auto sparams = llama_sampler_chain_default_params();
    llama_sampler * chain = llama_sampler_chain_init(sparams);
    if (!chain) return nullptr;
    if (!biases.empty()) {
        llama_sampler * lb = llama_sampler_init_logit_bias(n_vocab, (int32_t)biases.size(), biases.data());
        if (!lb) { llama_sampler_free(chain); return nullptr; }
        llama_sampler_chain_add(chain, lb);
    }
    llama_sampler * greedy = llama_sampler_init_greedy();
    if (!greedy) { llama_sampler_free(chain); return nullptr; }
    llama_sampler_chain_add(chain, greedy);
    return chain;
}

static bool batch_set_tokens(llama_batch_ext * batch, const llama_token * tokens, int32_t n_tokens, llama_pos pos_0) {
    if (!batch || !tokens || n_tokens <= 0) return false;
    llama_batch_ext_clear(batch);
    for (int32_t i = 0; i < n_tokens; ++i) {
        const int32_t idx = llama_batch_ext_add_token(batch, 0, tokens[i]);
        if (idx < 0) return false;
        const llama_pos pos = pos_0 + i;
        llama_batch_ext_set_pos(batch, idx, &pos);
    }
    llama_batch_ext_set_output_logits(batch, n_tokens - 1, true);
    return true;
}

static bool check_repeat_loop(const std::vector<llama_token> & gen) {
    size_t n = gen.size();
    if (n >= 6) {
        llama_token last = gen.back();
        int same = 0;
        for (size_t i = n; i > 0 && gen[i - 1] == last; --i) same++;
        if (same >= 6) return true;
    }
    if (n >= 12) {
        bool match3 = true;
        for (size_t k = 0; k < 4; ++k) {
            llama_token t = gen[n - 4 + k];
            if (gen[n - 8 + k] != t || gen[n - 12 + k] != t) {
                match3 = false;
                break;
            }
        }
        if (match3) return true;
    }
    return false;
}

struct KvPrivacyGuard {
    NeuralEngineHandle * h;
    ~KvPrivacyGuard() {
        if (h) {
            h->deadline_ms.store(0, std::memory_order_relaxed);
            h->active_epoch.store(0, std::memory_order_release);
            if (h->ctx) {
                // Scrub user dictation tokens from KV cache immediately after inference
                llama_memory_clear(llama_get_memory(h->ctx), true);
            }
        }
    }
};

} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_akshaykadam_pixelboard_extension_rambler_RamblerNeuralBanglaEngine_nativeInit(
        JNIEnv * env, jclass /*cls*/, jstring jModelPath, jint jThreads) {
    try {
        if (!jModelPath) return 0;
        const char * pathChars = env->GetStringUTFChars(jModelPath, nullptr);
        if (!pathChars) return 0;
        std::string modelPath(pathChars);
        env->ReleaseStringUTFChars(jModelPath, pathChars);

        std::call_once(g_backend_init_once, []() {
            llama_log_set(quiet_log, nullptr);
            llama_backend_init();
        });

        auto h = std::make_shared<NeuralEngineHandle>();

        llama_model_params mparams = llama_model_default_params();
        mparams.n_gpu_layers = 0;
        mparams.load_mode = LLAMA_LOAD_MODE_MMAP;

        h->model = llama_model_load_from_file(modelPath.c_str(), mparams);
        if (!h->model) {
            LOGE("Failed to load GGUF model: %s", modelPath.c_str());
            return 0;
        }

        int nThreads = std::max(1, std::min(4, (int)jThreads));
        llama_context_params cparams = llama_context_default_params();
        cparams.n_ctx = 512;
        cparams.n_batch = 256;
        cparams.n_threads = nThreads;
        cparams.n_threads_batch = nThreads;
        cparams.no_perf = true;
        cparams.abort_callback = abort_callback;
        cparams.abort_callback_data = h.get();

        h->ctx = llama_init_from_model(h->model, cparams);
        if (!h->ctx) {
            LOGE("Failed to create llama_context");
            return 0;
        }

        auto sparams = llama_sampler_chain_default_params();
        h->smpl_mixed = llama_sampler_chain_init(sparams);
        if (!h->smpl_mixed) {
            LOGE("Failed to create llama_sampler_chain");
            return 0;
        }
        llama_sampler * greedy = llama_sampler_init_greedy();
        if (!greedy) {
            LOGE("Failed to create greedy sampler");
            return 0;
        }
        llama_sampler_chain_add(h->smpl_mixed, greedy);

        const llama_vocab * vocab = llama_model_get_vocab(h->model);
        if (!vocab) {
            LOGE("Failed to get model vocab");
            return 0;
        }
        h->smpl_bn = build_bn_only_sampler(vocab);
        if (!h->smpl_bn) {
            LOGE("Failed to create bn-only sampler");
            return 0;
        }

        h->batch = llama_batch_ext_init(h->ctx);
        if (!h->batch) {
            LOGE("Failed to create llama_batch_ext");
            return 0;
        }

        jlong id = (jlong)g_next_handle_id.fetch_add(1, std::memory_order_relaxed);
        {
            std::lock_guard<std::mutex> lk(g_registry_mu);
            g_registry.emplace(id, std::move(h));
        }
        LOGI("Loaded Rambler neural GGUF (%s) id=%lld threads=%d", modelPath.c_str(), (long long)id, nThreads);
        return id;
    } catch (...) {
        LOGE("Unhandled C++ exception in nativeInit");
        return 0;
    }
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_akshaykadam_pixelboard_extension_rambler_RamblerNeuralBanglaEngine_nativeInfer(
        JNIEnv * env, jclass /*cls*/, jlong jHandle, jint jMode, jbyteArray jInputUtf8, jint jTimeoutMs) {
    try {
        if (jHandle <= 0 || !jInputUtf8) return nullptr;
        auto h = lookup_handle(jHandle);
        if (!h || h->closing.load(std::memory_order_acquire)) return nullptr;

        jsize inLen = env->GetArrayLength(jInputUtf8);
        if (inLen <= 0 || inLen > 1200) return nullptr;
        std::string input((size_t)inLen, '\0');
        env->GetByteArrayRegion(jInputUtf8, 0, inLen, reinterpret_cast<jbyte *>(&input[0]));
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            return nullptr;
        }
        // Strip embedded NUL bytes defensively
        input.erase(std::remove(input.begin(), input.end(), '\0'), input.end());
        if (input.empty()) return nullptr;

        std::lock_guard<std::mutex> lock(h->infer_mu);
        if (h->closing.load(std::memory_order_acquire) || !h->model || !h->ctx || !h->smpl_mixed || !h->smpl_bn || !h->batch) {
            return nullptr;
        }

        // Advance active_epoch past any prior cancel_epoch; external nativeCancel bumps cancel_epoch >= active_epoch
        uint64_t nextEpoch = h->cancel_epoch.load(std::memory_order_acquire) + 1;
        h->active_epoch.store(nextEpoch, std::memory_order_release);
        h->deadline_ms.store(jTimeoutMs > 0 ? (now_monotonic_ms() + (int64_t)jTimeoutMs) : 0, std::memory_order_relaxed);
        KvPrivacyGuard privacyGuard{h.get()};

        int mode = std::max(0, std::min(2, (int)jMode));
        const llama_vocab * vocab = llama_model_get_vocab(h->model);
        if (!vocab) return nullptr;

        // Tokenize template segments with parse_special=true and raw user input with parse_special=false
        // to completely prevent special-token / turn-boundary injection. Keep the leading space attached
        // to user input (" " + input) so Gemma-3 SentencePiece merges the leading U+2581 space with the
        // first word identically to full-prompt PyTorch tokenization (verified 8/8 exact token ID parity).
        std::string prefix = "<start_of_turn>user\n[BN" + std::to_string(mode) + "]";
        std::string spacedInput = " " + input;
        std::string suffix = "<end_of_turn>\n<start_of_turn>model\n";
        std::vector<llama_token> promptToks;
        promptToks.reserve(spacedInput.size() + 32);
        if (!tokenize_append(vocab, prefix, true, true, promptToks)) return nullptr;
        if (!tokenize_append(vocab, spacedInput, false, false, promptToks)) return nullptr;
        if (!tokenize_append(vocab, suffix, false, true, promptToks)) return nullptr;

        if (promptToks.empty() || promptToks.size() > 240) return nullptr;

        llama_sampler * activeSmpl = (mode == 1) ? h->smpl_mixed : h->smpl_bn;
        llama_memory_clear(llama_get_memory(h->ctx), true);
        llama_sampler_reset(activeSmpl);
        if (!batch_set_tokens(h->batch, promptToks.data(), (int32_t)promptToks.size(), 0)) return nullptr;
        if (llama_process(h->ctx, LLAMA_PROCESS_TYPE_DECODE, h->batch) != 0) return nullptr;

        int maxNew = std::min(224, std::max(24, (int)(promptToks.size() * 1.65) + 16));
        int ctxBudget = 510 - (int)promptToks.size();
        if (ctxBudget <= 0) return nullptr;
        maxNew = std::min(maxNew, ctxBudget);

        std::vector<llama_token> gen;
        gen.reserve((size_t)maxNew);
        llama_pos curPos = (llama_pos)promptToks.size();
        bool completed = false;

        for (int step = 0; step < maxNew; ++step) {
            if (abort_callback(h.get())) return nullptr;
            llama_token tok = llama_sampler_sample(activeSmpl, h->ctx, -1);
            if (llama_vocab_is_eog(vocab, tok)) {
                completed = true;
                break;
            }
            gen.push_back(tok);
            if (check_repeat_loop(gen)) return nullptr;
            if (step + 1 < maxNew) {
                if (!batch_set_tokens(h->batch, &tok, 1, curPos++)) return nullptr;
                if (llama_process(h->ctx, LLAMA_PROCESS_TYPE_DECODE, h->batch) != 0) return nullptr;
            }
        }

        if (!completed || gen.empty()) return nullptr;
        std::string out = detokenize_vec(vocab, gen);
        if (out.empty()) return nullptr;

        // Return raw UTF-8 jbyteArray (never NewStringUTF, which aborts ART on 4-byte UTF-8 / byte fallback)
        jbyteArray jOut = env->NewByteArray((jsize)out.size());
        if (!jOut) return nullptr;
        env->SetByteArrayRegion(jOut, 0, (jsize)out.size(), reinterpret_cast<const jbyte *>(out.data()));
        return jOut;
    } catch (...) {
        LOGE("Unhandled C++ exception in nativeInfer");
        return nullptr;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_akshaykadam_pixelboard_extension_rambler_RamblerNeuralBanglaEngine_nativeCancel(
        JNIEnv * /*env*/, jclass /*cls*/, jlong jHandle) {
    try {
        auto h = lookup_handle(jHandle);
        if (!h) return;
        uint64_t act = h->active_epoch.load(std::memory_order_acquire);
        uint64_t target = act > 0 ? act : (h->cancel_epoch.load(std::memory_order_acquire) + 1);
        h->cancel_epoch.store(target, std::memory_order_release);
    } catch (...) {
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_akshaykadam_pixelboard_extension_rambler_RamblerNeuralBanglaEngine_nativeFree(
        JNIEnv * /*env*/, jclass /*cls*/, jlong jHandle) {
    try {
        if (jHandle <= 0) return;
        std::shared_ptr<NeuralEngineHandle> h;
        {
            std::lock_guard<std::mutex> lk(g_registry_mu);
            auto it = g_registry.find(jHandle);
            if (it != g_registry.end()) {
                h = std::move(it->second);
                g_registry.erase(it);
            }
        }
        if (!h) return;
        h->closing.store(true, std::memory_order_release);
        h->cancel_epoch.fetch_add(1, std::memory_order_release);
        // Wait for any in-flight inference to exit before shared_ptr destructor frees llama resources
        {
            std::lock_guard<std::mutex> lock(h->infer_mu);
        }
    } catch (...) {
    }
}
