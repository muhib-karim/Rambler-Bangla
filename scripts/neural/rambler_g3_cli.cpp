#include "llama.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <string>
#include <unordered_set>
#include <vector>

static void quiet_log(ggml_log_level level, const char * text, void * user_data) {
    (void)user_data;
    if (level >= GGML_LOG_LEVEL_ERROR) {
        std::fputs(text, stderr);
    }
}

static void append_utf8(std::string & out, uint32_t cp) {
    if (cp <= 0x7F) {
        out.push_back((char)cp);
    } else if (cp <= 0x7FF) {
        out.push_back((char)(0xC0 | ((cp >> 6) & 0x1F)));
        out.push_back((char)(0x80 | (cp & 0x3F)));
    } else if (cp <= 0xFFFF) {
        out.push_back((char)(0xE0 | ((cp >> 12) & 0x0F)));
        out.push_back((char)(0x80 | ((cp >> 6) & 0x3F)));
        out.push_back((char)(0x80 | (cp & 0x3F)));
    } else {
        out.push_back((char)(0xF0 | ((cp >> 18) & 0x07)));
        out.push_back((char)(0x80 | ((cp >> 12) & 0x3F)));
        out.push_back((char)(0x80 | ((cp >> 6) & 0x3F)));
        out.push_back((char)(0x80 | (cp & 0x3F)));
    }
}

static bool hex4(const std::string & s, size_t pos, uint32_t & val) {
    if (pos + 4 > s.size()) return false;
    uint32_t r = 0;
    for (int i = 0; i < 4; ++i) {
        char c = s[pos + i];
        r <<= 4;
        if (c >= '0' && c <= '9') r |= (uint32_t)(c - '0');
        else if (c >= 'a' && c <= 'f') r |= (uint32_t)(c - 'a' + 10);
        else if (c >= 'A' && c <= 'F') r |= (uint32_t)(c - 'A' + 10);
        else return false;
    }
    val = r;
    return true;
}

static size_t skip_ws(const std::string & s, size_t i) {
    while (i < s.size() && (s[i] == ' ' || s[i] == '\t' || s[i] == '\r' || s[i] == '\n')) ++i;
    return i;
}

static bool parse_json_string(const std::string & s, size_t & i, std::string & out) {
    out.clear();
    if (i >= s.size() || s[i] != '"') return false;
    ++i;
    while (i < s.size()) {
        char c = s[i++];
        if (c == '"') return true;
        if (c == '\\') {
            if (i >= s.size()) return false;
            char e = s[i++];
            switch (e) {
                case '"': out.push_back('"'); break;
                case '\\': out.push_back('\\'); break;
                case '/': out.push_back('/'); break;
                case 'b': out.push_back('\b'); break;
                case 'f': out.push_back('\f'); break;
                case 'n': out.push_back('\n'); break;
                case 'r': out.push_back('\r'); break;
                case 't': out.push_back('\t'); break;
                case 'u': {
                    uint32_t cp = 0;
                    if (!hex4(s, i, cp)) return false;
                    i += 4;
                    if (cp >= 0xD800 && cp <= 0xDBFF && i + 6 <= s.size() && s[i] == '\\' && s[i + 1] == 'u') {
                        uint32_t lo = 0;
                        if (hex4(s, i + 2, lo) && lo >= 0xDC00 && lo <= 0xDFFF) {
                            cp = 0x10000 + (((cp - 0xD800) << 10) | (lo - 0xDC00));
                            i += 6;
                        }
                    }
                    append_utf8(out, cp);
                    break;
                }
                default: return false;
            }
        } else {
            out.push_back(c);
        }
    }
    return false;
}

struct JsonRecord {
    std::string id;
    int mode = 0;
    std::string input;
    std::string text;
};

static bool parse_json_record(const std::string & line, JsonRecord & rec) {
    rec = JsonRecord();
    size_t i = skip_ws(line, 0);
    if (i >= line.size() || line[i] != '{') return false;
    ++i;
    while (i < line.size()) {
        i = skip_ws(line, i);
        if (i < line.size() && line[i] == '}') return true;
        std::string key;
        if (!parse_json_string(line, i, key)) return false;
        i = skip_ws(line, i);
        if (i >= line.size() || line[i] != ':') return false;
        i = skip_ws(line, i + 1);
        if (i >= line.size()) return false;
        if (line[i] == '"') {
            std::string val;
            if (!parse_json_string(line, i, val)) return false;
            if (key == "id") rec.id = val;
            else if (key == "input") rec.input = val;
            else if (key == "text") rec.text = val;
        } else if (line[i] == '-' || (line[i] >= '0' && line[i] <= '9')) {
            size_t start = i;
            if (line[i] == '-') ++i;
            while (i < line.size() && line[i] >= '0' && line[i] <= '9') ++i;
            int iv = std::atoi(line.substr(start, i - start).c_str());
            if (key == "mode") rec.mode = iv;
        } else {
            int depth = 0;
            bool in_str = false;
            while (i < line.size()) {
                char c = line[i];
                if (in_str) {
                    if (c == '\\' && i + 1 < line.size()) { i += 2; continue; }
                    if (c == '"') in_str = false;
                } else {
                    if (c == '"') in_str = true;
                    else if (c == '{' || c == '[') depth++;
                    else if (c == '}' || c == ']') {
                        if (depth == 0) break;
                        depth--;
                    } else if (c == ',' && depth == 0) break;
                }
                ++i;
            }
        }
        i = skip_ws(line, i);
        if (i < line.size() && line[i] == ',') { ++i; continue; }
        if (i < line.size() && line[i] == '}') return true;
    }
    return false;
}

static std::string json_escape(const std::string & s) {
    std::string out = "\"";
    out.reserve(s.size() + 8);
    for (unsigned char c : s) {
        switch (c) {
            case '"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\b': out += "\\b"; break;
            case '\f': out += "\\f"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (c < 0x20) {
                    char buf[8];
                    std::snprintf(buf, sizeof(buf), "\\u%04x", (unsigned)c);
                    out += buf;
                } else {
                    out.push_back((char)c);
                }
                break;
        }
    }
    out.push_back('"');
    return out;
}

static std::vector<llama_token> tokenize_vec(
        const llama_vocab * vocab,
        const std::string & text,
        bool add_special,
        bool parse_special) {
    int32_t cap = (int32_t)text.size() + 32;
    std::vector<llama_token> toks(cap);
    int32_t n = llama_tokenize(vocab, text.c_str(), (int32_t)text.size(), toks.data(), cap, add_special, parse_special);
    if (n < 0) {
        toks.resize((size_t)(-n) + 8);
        n = llama_tokenize(vocab, text.c_str(), (int32_t)text.size(), toks.data(), (int32_t)toks.size(), add_special, parse_special);
    }
    if (n < 0) return {};
    toks.resize((size_t)n);
    return toks;
}

static std::string detokenize_vec(
        const llama_vocab * vocab,
        const std::vector<llama_token> & toks,
        bool remove_special,
        bool unparse_special) {
    if (toks.empty()) return "";
    int32_t cap = (int32_t)toks.size() * 16 + 64;
    std::string out(cap, '\0');
    int32_t n = llama_detokenize(vocab, toks.data(), (int32_t)toks.size(), &out[0], cap, remove_special, unparse_special);
    if (n < 0) {
        out.resize((size_t)(-n) + 64);
        n = llama_detokenize(vocab, toks.data(), (int32_t)toks.size(), &out[0], (int32_t)out.size(), remove_special, unparse_special);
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
    // Whitelist exact sentinel tokens (__P0__, __P1__, __P2__) so Pure Bangla modes never break masked spans.
    std::unordered_set<llama_token> keep;
    const std::string sent_probe = "__P0__ __P1__ __P2__ __P0__-এ __P1__-এর __P2__।";
    for (llama_token t : tokenize_vec(vocab, sent_probe, false, false)) keep.insert(t);
    for (llama_token t : tokenize_vec(vocab, " __P0__ __P1__ __P2__", false, false)) keep.insert(t);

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
    if (!biases.empty()) {
        llama_sampler_chain_add(chain, llama_sampler_init_logit_bias(n_vocab, (int32_t)biases.size(), biases.data()));
    }
    llama_sampler_chain_add(chain, llama_sampler_init_greedy());
    return chain;
}

static std::string build_prompt(int mode, const std::string & input) {
    return "<start_of_turn>user\n[BN" + std::to_string(mode) + "] " + input + "<end_of_turn>\n<start_of_turn>model\n";
}

static void batch_set_tokens(llama_batch_ext * batch, const llama_token * tokens, int32_t n_tokens, llama_pos pos_0) {
    llama_batch_ext_clear(batch);
    for (int32_t i = 0; i < n_tokens; ++i) {
        const int32_t idx = llama_batch_ext_add_token(batch, 0, tokens[i]);
        const llama_pos pos = pos_0 + i;
        llama_batch_ext_set_pos(batch, idx, &pos);
    }
    llama_batch_ext_set_output_logits(batch, n_tokens - 1, true);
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

static std::string int_array_json(const std::vector<llama_token> & v) {
    std::string s = "[";
    for (size_t i = 0; i < v.size(); ++i) {
        if (i) s += ',';
        s += std::to_string((int)v[i]);
    }
    s += "]";
    return s;
}

static int run_parity(const char * model_path, const char * in_path, const char * out_path) {
    llama_log_set(quiet_log, nullptr);
    llama_backend_init();
    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = 0;
    mparams.load_mode = LLAMA_LOAD_MODE_MMAP;
    llama_model * model = llama_model_load_from_file(model_path, mparams);
    if (!model) {
        std::fprintf(stderr, "Failed to load model: %s\n", model_path);
        return 1;
    }
    const llama_vocab * vocab = llama_model_get_vocab(model);
    std::printf(
        "VOCAB_INFO n_vocab=%d bos=%d eos=%d eot=%d add_bos=%d\n",
        llama_vocab_n_tokens(vocab),
        llama_vocab_bos(vocab),
        llama_vocab_eos(vocab),
        llama_vocab_eot(vocab),
        (int)llama_vocab_get_add_bos(vocab)
    );
    std::ifstream fin(in_path);
    std::ofstream fout(out_path);
    std::string line;
    JsonRecord rec;
    while (std::getline(fin, line)) {
        if (line.empty()) continue;
        if (!parse_json_record(line, rec)) return 1;
        std::string raw_in = rec.text.empty() ? rec.input : rec.text;
        std::string prompt = build_prompt(rec.mode, raw_in);
        auto toks = tokenize_vec(vocab, prompt, true, true);
        std::string detok = detokenize_vec(vocab, toks, true, false);
        // Compare JNI 3-segment tokenization (old trailing-space prefix vs space-prefixed user input)
        std::vector<llama_token> t_old, t_fix;
        {
            auto p1 = tokenize_vec(vocab, "<start_of_turn>user\n[BN" + std::to_string(rec.mode) + "] ", true, true);
            auto p2 = tokenize_vec(vocab, raw_in, false, false);
            auto p3 = tokenize_vec(vocab, "<end_of_turn>\n<start_of_turn>model\n", false, true);
            t_old.insert(t_old.end(), p1.begin(), p1.end());
            t_old.insert(t_old.end(), p2.begin(), p2.end());
            t_old.insert(t_old.end(), p3.begin(), p3.end());
        }
        {
            auto p1 = tokenize_vec(vocab, "<start_of_turn>user\n[BN" + std::to_string(rec.mode) + "]", true, true);
            auto p2 = tokenize_vec(vocab, " " + raw_in, false, false);
            auto p3 = tokenize_vec(vocab, "<end_of_turn>\n<start_of_turn>model\n", false, true);
            t_fix.insert(t_fix.end(), p1.begin(), p1.end());
            t_fix.insert(t_fix.end(), p2.begin(), p2.end());
            t_fix.insert(t_fix.end(), p3.begin(), p3.end());
        }
        fout << "{\"id\":" << json_escape(rec.id)
             << ",\"toks\":" << int_array_json(toks)
             << ",\"toks_3seg_old\":" << int_array_json(t_old)
             << ",\"toks_3seg_fix\":" << int_array_json(t_fix)
             << ",\"detok\":" << json_escape(detok) << "}\n";
    }
    fout.flush();
    llama_model_free(model);
    llama_backend_free();
    return 0;
}

int main(int argc, char ** argv) {
    if (argc >= 5 && std::strcmp(argv[1], "--parity-check") == 0) {
        return run_parity(argv[2], argv[3], argv[4]);
    }
    if (argc < 5) {
        std::fprintf(stderr, "Usage:\n  %s --parity-check <model.gguf> <in.jsonl> <out.jsonl>\n  %s <model.gguf> <in.jsonl> <out.jsonl> <n_threads> [force_decode_n]\n", argv[0], argv[0]);
        return 2;
    }
    const char * model_path = argv[1];
    const char * in_path = argv[2];
    const char * out_path = argv[3];
    int n_threads = std::max(1, std::atoi(argv[4]));
    int force_decode_n = (argc >= 6) ? std::atoi(argv[5]) : 0;

    llama_log_set(quiet_log, nullptr);
    llama_backend_init();

    auto t_load0 = std::chrono::steady_clock::now();
    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = 0;
    mparams.load_mode = LLAMA_LOAD_MODE_MMAP;
    llama_model * model = llama_model_load_from_file(model_path, mparams);
    if (!model) {
        std::fprintf(stderr, "Failed to load model: %s\n", model_path);
        return 1;
    }
    auto t_load1 = std::chrono::steady_clock::now();
    double load_ms = std::chrono::duration<double, std::milli>(t_load1 - t_load0).count();

    const llama_vocab * vocab = llama_model_get_vocab(model);
    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = 512;
    cparams.n_batch = 512;
    cparams.n_threads = n_threads;
    cparams.n_threads_batch = n_threads;
    cparams.no_perf = true;

    llama_context * ctx = llama_init_from_model(model, cparams);
    if (!ctx) {
        std::fprintf(stderr, "Failed to create context\n");
        llama_model_free(model);
        return 1;
    }

    auto sparams = llama_sampler_chain_default_params();
    llama_sampler * smpl_mixed = llama_sampler_chain_init(sparams);
    llama_sampler_chain_add(smpl_mixed, llama_sampler_init_greedy());
    llama_sampler * smpl_bn = build_bn_only_sampler(vocab);
    llama_batch_ext * batch = llama_batch_ext_init(ctx);

    std::ifstream fin(in_path);
    std::ofstream fout(out_path);
    if (!fin || !fout) return 1;

    std::string line;
    JsonRecord rec;
    int count = 0;
    while (std::getline(fin, line)) {
        if (line.empty()) continue;
        if (!parse_json_record(line, rec)) return 1;
        int mode = std::max(0, std::min(2, rec.mode));
        auto t0 = std::chrono::steady_clock::now();

        std::string prompt = build_prompt(mode, rec.input);
        auto prompt_toks = tokenize_vec(vocab, prompt, true, true);
        if (prompt_toks.size() > 240) {
            prompt_toks.resize(240);
        }

        llama_sampler * smpl = (mode == 1) ? smpl_mixed : smpl_bn;
        llama_memory_clear(llama_get_memory(ctx), true);
        llama_sampler_reset(smpl);
        batch_set_tokens(batch, prompt_toks.data(), (int32_t)prompt_toks.size(), 0);
        if (llama_process(ctx, LLAMA_PROCESS_TYPE_DECODE, batch) != 0) {
            std::fprintf(stderr, "Prefill failed for %s\n", rec.id.c_str());
            return 1;
        }
        auto t_pre = std::chrono::steady_clock::now();

        int max_new = force_decode_n > 0
            ? force_decode_n
            : std::min(256, std::max(24, (int)(prompt_toks.size() * 1.65) + 16));
        std::vector<llama_token> gen;
        gen.reserve((size_t)max_new);
        const char * stop_reason = "max_new";
        llama_pos cur_pos = (llama_pos)prompt_toks.size();

        for (int step = 0; step < max_new; ++step) {
            llama_token tok = llama_sampler_sample(smpl, ctx, -1);
            if (force_decode_n <= 0 && llama_vocab_is_eog(vocab, tok)) {
                stop_reason = "eos";
                break;
            }
            if (llama_vocab_is_eog(vocab, tok)) {
                tok = (llama_token)100; // safe non-eog token during fixed-length bench
            }
            gen.push_back(tok);
            if (force_decode_n <= 0 && check_repeat_loop(gen)) {
                if (gen.size() >= 6) {
                    llama_token last = gen.back();
                    while (gen.size() > 1 && gen.back() == last) gen.pop_back();
                }
                stop_reason = "repeat_guard";
                break;
            }
            if (step + 1 < max_new) {
                batch_set_tokens(batch, &tok, 1, cur_pos++);
                if (llama_process(ctx, LLAMA_PROCESS_TYPE_DECODE, batch) != 0) {
                    std::fprintf(stderr, "Decode failed for %s step %d\n", rec.id.c_str(), step);
                    return 1;
                }
            }
        }

        std::string out_text = detokenize_vec(vocab, gen, true, false);
        auto t1 = std::chrono::steady_clock::now();
        double pre_ms = std::chrono::duration<double, std::milli>(t_pre - t0).count();
        double dec_ms = std::chrono::duration<double, std::milli>(t1 - t_pre).count();
        double ms = std::chrono::duration<double, std::milli>(t1 - t0).count();

        fout << "{\"id\":" << json_escape(rec.id)
             << ",\"mode\":" << mode
             << ",\"output\":" << json_escape(out_text)
             << ",\"n_in\":" << prompt_toks.size()
             << ",\"n_out\":" << gen.size()
             << ",\"pre_ms\":" << pre_ms
             << ",\"dec_ms\":" << dec_ms
             << ",\"ms\":" << ms
             << ",\"stop_reason\":" << json_escape(stop_reason)
             << "}\n";
        count++;
        if (count % 50 == 0) {
            fout.flush();
            std::printf("EVAL_PROGRESS %d\n", count);
            std::fflush(stdout);
        }
    }
    fout.flush();
    double vm_rss_mb = 0.0, vm_hwm_mb = 0.0;
    {
        std::ifstream sf("/proc/self/status");
        std::string sline;
        while (std::getline(sf, sline)) {
            if (sline.rfind("VmRSS:", 0) == 0) vm_rss_mb = std::atof(sline.c_str() + 6) / 1024.0;
            else if (sline.rfind("VmHWM:", 0) == 0) vm_hwm_mb = std::atof(sline.c_str() + 6) / 1024.0;
        }
    }
    std::printf("EVAL_DONE total=%d LOAD_MS=%.1f VM_RSS_MB=%.2f VM_HWM_MB=%.2f\n", count, load_ms, vm_rss_mb, vm_hwm_mb);

    llama_batch_ext_free(batch);
    llama_sampler_free(smpl_bn);
    llama_sampler_free(smpl_mixed);
    llama_free(ctx);
    llama_model_free(model);
    llama_backend_free();
    return 0;
}
