# Rambler Neural Bangla Engine — Engineering Findings & Cloud Continuation Guide

> **Branch:** `feat/neural-bangla-engine` (branched from `main` at `67cab9d`, `v36.0.0`)  
> **Target:** Zero-config, 100% offline on-device neural Bangla (`বাংলা`) & Mixed (`abc → বাংলা`) dictation corrector running via `llama.cpp` JNI inside patched Gboard `18.5.4` (`18.5.4.993608717-release-arm64-v8a`), with fail-closed fallback to `GboardRamblerScriptFix.processVoice()`.

---

## 1. Product Requirements & Hard Constraints

1. **3-Mode Routing (English keyboards untouched):**
   - **English / Unset keyboard:** Completely bypassed (stock Rambler+ handles English well).
   - **Mode `0` (`ALL_BANGLA` + Bengali digits ON, default):** Pure Bengali output with Bengali numerals (`০-৯`), fixing ASR misspellings, homophones, Banglish leaks, and English loanword transliterations.
   - **Mode `1` (`MIXED_BN_EN`):** Mixed Bangla + English with ASCII numerals (`0-9`); fixes Bengali/Banglish words while **strictly preserving genuine English words, brands, acronyms, and CamelCase in Latin script**.
   - **Mode `2` (`ALL_BANGLA` + Bengali digits OFF):** Pure Bengali output with ASCII numerals (`0-9`).
2. **Zero-Config, Zero API Keys:**
   - Users install the patched APK and enable Rambler+. The offline GGUF model automatically downloads in the background over Wi-Fi/unmetered networks from an allowlisted GitHub Release URL with resumable HTTP `Range`, GGUF magic + streaming SHA-256 verification, and instant fail-closed fallback until ready.
3. **Universal `arm64-v8a` Android Compatibility:**
   - Must run on **all** 64-bit Android phones (4–6 GB budget devices through flagships) with **zero `SIGILL` crashes** — compiled strictly with baseline `-march=armv8-a` (`-DGGML_CPU_ALL_VARIANTS=OFF -DGGML_CPU_ARM_ARCH=armv8-a -DGGML_NATIVE=OFF -DGGML_LLAMAFILE=OFF`), 16 KB ELF page alignment (`-Wl,-z,max-page-size=16384`), static C++ STL (`c++_static`, zero `libc++_shared.so`), Android 14+ W^X read-only `.so` extraction, Direct Boot safety, `mmap`, 45s idle unload, and `onTrimMemory`/`onLowMemory`/`onDestroy` cleanup.
4. **No Proprietary/Model Binaries in Git:**
   - The `.gguf` model is hosted on GitHub Releases (`neural-v1` tag, `rambler-gemma3-270m.gguf`), never committed to git.
   - `extensions/rambler-enhancements/src/main/cpp/rambler_neural_jni.cpp` and compiled universal `extensions/rambler-enhancements/native-payload/arm64-v8a/librambler_neural_jni.so` are staged in this branch with deterministic GZIP packaging (`5.5 MB` raw → `2.24 MB` gzipped / `~3.0 MB` Base64 DEX).

---

## 2. Architecture Selection & Verified On-Device Hardware Benchmarks

Six candidate architectures were evaluated (`google/mt5-small`, `google/mt5-base`, `csebuetnlp/banglat5`, `Qwen/Qwen3-0.6B`, `unsloth/gemma-3-270m-it`, `unsloth/gemma-3-1b-it`).

**Winner: `unsloth/gemma-3-270m-it`** (`18` layers, `d=640`, `d_ff=2048`, GQA `4:1`, `100M` non-embedding body, `262,144` vocab, tied `token_embd`/`lm_head`):
- **Tokenizer:** `1,516/1,516` (`100%`) byte-exact roundtrip across all holdout buckets (`0` `<unk>`), `28–36%` fewer tokens than pruned `mT5-small` (`~16` Mixed / `~21` Bangla tokens per sentence).
- **Verified real speed & RAM on 3 budget Cortex-A510 LITTLE cores (`cpuset 0-2`)** using universal `-march=armv8-a` `rambler_g3_cli` + `161.39 MiB` `q4km-embq4_0` GGUF:
  - `n_threads=3`: **`tot_p50 = 319.7 ms`**, `tot_avg = 314.9 ms`, `max = 461.3 ms`, `LOAD_MS = 439.2 ms`, `VM_RSS = 299.61 MiB`, `VM_HWM = 299.62 MiB` (~`120–160 ms` on real phone big cores).
  - `n_threads=2`: `tot_p50 = 374.9 ms`, `max = 476.3 ms`, `VM_HWM = 299.44 MiB`.
- **Training hardware requirement:** `gemma-3-270m-it` **overflows to NaN in FP16** — must train in `amp_bf16` + FP32 master weights on A100/L4/H100 (do **not** use Colab T4). Chunked masked `lm_head` over `shift_labels != -100` (`scripts/neural/train_gemma3.py`) runs `micro_bs=64, eff_bs=256` at **`~435–450 ex/s`** (~34 min for 2 epochs of 445k rows on A100-40GB).

### Abandoned Approaches (Do Not Repeat)
- **`Qwen/Qwen3-0.6B`:** ~70 tokens per Bengali sentence (`3.3×` slower on CPU), brand hallucinations.
- **`csebuetnlp/banglat5`:** Drops curly quotes & ZWNJ to `<unk>`, slower on budget cores.
- **`google/mt5-small` (pruned 32k vocab):** `44M` transformer body achieved only `6.6%` exact on `eval_openslr_whisper` (vs Gemma-3's `14.2%` even on noisy v1 data).
- **`Qwen/Qwen2.5-7B-Instruct` synthetic Bengali teacher:** Generated Bengali gibberish (`airport → দৈর্ঘ্য আপার্টিক্যাল্টার`), unwanted Bengali→English translations (`kal aamaar office... → the meeting room is in the office...`), paraphrases, and fullwidth CJK punctuation. **Always build datasets with `--no-teacher`.**
- **Flagship-only CMake flags (`-march=armv8.2-a+dotprod+fp16+i8mm`):** Causes `SIGILL` on older/budget `arm64-v8a` phones.
- **Embedding quant types `q4_k` / `q6_k`:** Fail on Gemma-3-270M because `d=640` is not divisible by 256 (`640 % 32 == 0`, so valid `--token-embedding-type` values are `q4_0`, `q5_0`, `q8_0`).

---

## 3. Zero-Leakage 1,516-Item Holdout & 5 Hard Acceptance Gates

Locked holdout benchmark: [`scripts/neural/eval_holdout.jsonl`](../scripts/neural/eval_holdout.jsonl) (`1,516` items across 8 buckets) scored by [`scripts/neural/score_p3_holdout.py`](../scripts/neural/score_p3_holdout.py):

| Gate | Bucket(s) | Count | Hard Acceptance Threshold |
| :--- | :--- | ---: | :--- |
| **Gate 1** | `eval_user_real` | 25 | `exact >= 90.0%` AND `CER <= 1.5%` |
| **Gate 2** | `eval_bn_clean` | 275 | `exact >= 97.0%` AND `CER < 0.50%` |
| **Gate 3** | `eval_mixed_clean` & `eval_mixed_noisy` | 78 + 78 | Clean: `exact >= 96.0%`, `CER < 0.80%`, `EN >= 99.0%`<br>Noisy: `WER < 0.5 * src_WER`, `EN >= 99.0%` |
| **Gate 4** | `eval_pure_english` | 200 | `exact >= 99.0%` |
| **Gate 5** | `eval_fp_traps` & `eval_openslr_whisper` | 85 + 500 | Traps: `SENT == 100.0%`, `exact >= 98.0%`<br>Whisper: `CER < 0.75 * src_CER` (`< 12.25%` for `src_CER=16.34%`) |
| *(Tracked)* | `eval_bn_noisy` | 275 | Monitored for strong Banglish + phonetic repair |

---

## 4. Training Progression (v1 → v2 → v3) & Key Experimental Results

### Run v1 (Diagnosed & Discarded — Qwen-7B Teacher Poisoning)
- **Setup:** 237k rows, 3 epochs, `lr=1.2e-4`, included Qwen-7B teacher pairs, lacked Aksharantar/CMUdict.
- **Result (`q4km`):** `eval_pure_english=100.0%` (Gate 4 PASS), `eval_bn_clean=96.36%`, `eval_openslr_whisper=14.20%` exact (2.15× mT5), but failed `eval_bn_noisy=0.36%`, `eval_mixed_noisy=2.56%`, `eval_user_real=28.0%` due to Qwen-7B generating English translations instead of Banglish→Bangla fixes.

### Run v2 (Clean Linguistic Data, `lr=1.2e-4` — Massive Jump)
- **Setup:** `444,808` train / `4,984` val (`leakage=0`, `--no-teacher`, AI4Bharat Aksharantar `80,402` Banglish pairs, CMU `20,772` En↔Bn loans, `144,346` Bangla Academy valid words, filtered OpenSLR-53 `BanglaASR` Whisper + 5-shard Wav2Vec2, OpenSubtitles, Tatoeba English), 2 epochs, `lr=1.2e-4` (`34.7 min` on A100, `val_EM=82.33%`, `val_CER=1.764%`, `val_loss=0.1402`).
- **Holdout Results across Quantizations:**

| Bucket | v2 `q4km-embq4_0` (162M) | v2 `q4km` (242M) | v2 `q8_0` (279M) |
| :--- | :---: | :---: | :---: |
| `eval_bn_clean` (275) | 95.64% (`CER 0.198%`) | **97.45%** (`CER 0.176%`, **PASS**) | **98.18%** (`CER 0.095%`, **PASS**) |
| `eval_bn_noisy` (275) | 56.36% (`CER 2.83%`) | 63.27% (`CER 2.03%`) | **64.00%** (`CER 1.86%`, from `36.22%` src!) |
| `eval_mixed_clean` (78) | **96.15%** (`EN 99.21%`) | 92.31% (`EN 94.44%`) | 92.31% (`EN 94.44%`) |
| `eval_mixed_noisy` (78) | 48.72% (`WER 8.54%`) | 55.13% (`WER 7.28%`) | **56.41%** (`WER 7.28%`, from `41.61%` src!) |
| `eval_pure_english` (200) | 98.00% (`CER 0.164%`) | 97.50% (`CER 0.404%`) | 97.50% (`CER 0.416%`) |
| `eval_fp_traps` (85) | 89.41% (`SENT 100%`) | 89.41% (`SENT 100%`) | 91.76% (`SENT 100%`) |
| `eval_user_real` (25) | 76.00% (`CER 2.63%`) | 80.00% (`CER 4.18%`) | **88.00%** (`22/25`, `CER 2.13%`, `SENT 100%`) |
| `eval_openslr_whisper` (500) | 8.60% (`CER 20.36%`) | 9.80% (`CER 19.05%`) | 9.60% (`CER 18.57%`, `WER 48.33%` vs `54.84%`) |

- **5 Exact Data/Training Bugs Identified in v2 (ALL FIXED in `scripts/neural/build_dataset_p2.py`):**
  1. `build_synthetic_mixed_from_bn` emitted invalid bare matra `-ে` (`internet-ে`), and `BN_CHAR_RE.search("internet-ে")` ran Banglish fallback on the whole token, destroying `internet-ে` → `e`. Fixed to emit `" এ"`/`"-এ"` and skip tokens containing Latin chars.
  2. `rich_mx_templates` mapped `check → চেক` and `miss → মিস` in Mode 1 (`14k` times), plus lacked generic Mode-1 English-word preservation across CMU loanwords (`transfer`, `health`, `doctor`, `bike`, `petrol`, `battery`, `darkmode`, `autolearn`). Fixed templates + added `16k` generic Mode-1 English preservation pairs.
  3. `en_full_trans_m0` (`22k` pairs) reused the exact same Tatoeba sentences as Mode-1 `en_identity`, causing Mode-0 transliteration bleed into Mode 1 (`Rate this app... → রাতে...`, `Sounds good. → sound-েজ গুড।`). Cut to `4.5k` strictly disjoint tail sentences + added `1.5k` sentence-initial capitalized English collision guards (`Rate/Take/Bar/ETA/Good/Sounds/Happy`).
  4. Missing negative traps for Dhaka proper noun `বারিধারা` (never `বাড়িধারা`), person name `জনি না আসলে`, `শ্মশানে শবদাহ`, and `en_adj` drop bug in Mode 0 (`accurate`). All fixed.
  5. OpenSLR-53 Whisper/Wav2Vec2 pairs with `CER > 0.22` taught wild hallucinations on garbled speech. Filtered to `cer <= 0.22`. Also lowered full fine-tuning LR from `1.2e-4` → `4e-5`.

### Run v3 (`lr=4e-5` + All 5 Data Fixes) — **CRITICAL PARITY DISCOVERY!!**
- **Setup:** `445,409` train / `4,874` val (`leakage=0`), 2 epochs, `lr=4e-5`, `micro_bs=64, eff_bs=256`.
- **Training Metrics (beat v2 at EVERY single checkpoint):**
  - Step 600: `val_loss=0.2608`, `val_EM=67.67%`, `val_CER=3.497%`
  - Step 1200: `val_loss=0.1887`, `val_EM=73.83%`, `val_CER=2.543%`
  - Step 1800: `val_loss=0.1585`, `val_EM=76.50%`, `val_CER=2.097%` (vs v2 `3.174%`)
  - Step 2400: `val_loss=0.1432`, `val_EM=78.67%`, `val_CER=1.681%` (vs v2 `1.830%`)
  - Step 3000: **`val_loss=0.1324`**, `val_EM=81.00%`, **`val_CER=1.526%`** (vs v2 `1.764%`)
- **Direct PyTorch BF16 Spot-Check on v3 `/content/g3_best` — 8/8 (100% PERFECT):**
  - `We made him cry.` → `We made him cry.` ✅
  - `Good morning everyone.` → `Good morning everyone.` ✅
  - `An izakaya is a Japanese-style pub.` → `An izakaya is a Japanese-style pub.` ✅
  - `আমরা কাল বেড়াতে যাব।` → `আমরা কাল বেড়াতে যাব।` ✅
  - `বাড়ির কাজ শেষ করে নাও।` → `বাড়ির কাজ শেষ করে নাও।` ✅
  - `টাকাটা transfer korey দিও।` → `টাকাটা transfer করে দিও।` ✅
  - `aamar health ভালো না.` → `আমার health ভালো না।` ✅
  - `Rate this app five stars.` → `Rate this app five stars.` ✅
- **CRITICAL BUG FOUND DURING GGUF EXPORT/EVAL (`rambler_g3_cli` vs PyTorch):**
  - Even though PyTorch BF16 got **8/8 (100% exact)** on the v3 checkpoint, the exported GGUFs (`q4km-embq5_0` `182M` and `q4km-embq8_0` `242M`) run through `rambler_g3_cli` regressed dramatically (`eval_pure_english` dropped to `60.0%`, `eval_bn_clean` to `89.45%`) and emitted a bizarre **`user\n`** / **`ইউজার`** (`user` in Bengali!) prefix at position 0 of generation:
    - `IN='We made him cry.'` → `OUT='user\nWe made him cry.'`
    - `IN='Good morning everyone.'` → `OUT='user\nGood morning everyone.'`
    - `IN='আমরা কাল বেড়াতে যাব।'` → `OUT='ইউজার কাল বেড়াতে যাব।'`
  - Furthermore, `PT_GGUF_PARITY` dropped from `20/20` (base) → `19/20` (v2) → **`18/20` (v3) EVEN ON `F16`**.
  - *(Note: The Colab A100 runtime timed out/pruned right as `q8_0` finished before `g3_holdout_summary.txt` for `q8_0` could be read, so the next cloud agent should diagnose this exact PyTorch↔GGUF mismatch first!)*

---

## 5. Exact Root-Cause Investigation Plan for the Next Cloud Agent (Priority #1)

**Do NOT blindly retrain before isolating why PyTorch BF16 got 8/8 exact while `llama.cpp` GGUF emitted `user\n` / `ইউজার`!** Investigate these 4 concrete hypotheses in order:

1. **Hypothesis 1 — `--outtype f16` FP16 Overflow in `convert_hf_to_gguf.py` (HIGHEST PROBABILITY):**
   - `scripts/neural/export_and_eval_g3.py` currently converts `/content/g3_best` with `--outtype f16`.
   - Gemma-3-270M is known to **overflow FP16** (dynamic range `65504`). Fine-tuning in FP32/BF16 pushes layer-norm / attention / embedding scales beyond FP16 precision or range, corrupting logits when cast to `f16` before `llama-quantize`!
   - **Test/Fix:** Convert with **`--outtype f32`** (or `--outtype bf16`) instead of `--outtype f16`, then compare `PT` vs `F32 GGUF` vs `BF16 GGUF` vs `Q8_0` vs `Q5_K_M` vs `Q4_K_M` on the 20 parity samples and those 8 test cases.
2. **Hypothesis 2 — `llama.cpp` Gemma-3 Sliding-Window KV Cache State Bleed Across Sequential `llama_memory_clear` Calls:**
   - Notice `PT_GGUF_PARITY` (20 items) was `18/20`, while the 1,516-item sequential run produced `user\n` on `We made him cry.` (`en_clean_119`) and `ইউজার` (`user`) on `আমরা কাল বেড়াতে যাব।`.
   - Test running `rambler_g3_cli` on a 1-item input (`We made him cry.`) vs after 100 items in the same `llama_context`, and test `llama_memory_clear(llama_get_memory(ctx), true)` vs `llama_memory_seq_rm(llama_get_memory(ctx), -1, -1, -1)` vs recreating `llama_context`!
   - Check `rambler_g3_cli.cpp` and `rambler_neural_jni.cpp` tokenization (`add_special=true, parse_special=true` vs PyTorch's exact token IDs `[2, 105, 2364, 107, 236840, 10589, 236770, 236842, ..., 106, 107, 105, 4368, 107]`). Note: `2364` is literally the token ID for `"user"` right after `105` (`<start_of_turn>`)! If `<start_of_turn>model\n` attends to a stale/misaligned position or corrupted attention norm in GGUF, it copies token `2364` (`user`)!
3. **Hypothesis 3 — `convert_hf_to_gguf.py` Gemma-3-270M Architecture Metadata / RoPE / Norm Parameters:**
   - Compare `unsloth/gemma-3-270m-it/config.json` vs `/content/g3_best/config.json` vs GGUF metadata dumped by `llama.cpp/gguf-py/scripts/gguf_dump.py` (especially `rope.freq_base`, `rope.freq_base_swa`, `attention.sliding_window`, `attention.key_length`, `final_logit_softcapping`, `rms_norm_eps`, and `add_bos_token`).
   - Also check whether `transformers 5.x` `model.save_pretrained()` changed any config fields or `tie_word_embeddings` behavior compared to base `unsloth/gemma-3-270m-it`!
4. **Hypothesis 4 — `Q4_K_M` Quantization Degradation on 100M Transformer Body + `imatrix`:**
   - **Always evaluate PyTorch BF16 directly on ALL 1,516 holdout items first** (~90s batched on A100 GPU) to confirm the trained model itself passes all 5/5 Hard Acceptance Gates before quantizing!
   - Then compute an importance matrix (`llama-imatrix`) on ~500 representative Bangla + Mixed + English calibration sentences and test `Q4_K_M` (`--token-embedding-type q5_0` or `q8_0`), `Q5_K_M`, and `Q8_0` (`279 MiB`). Note: `Q8_0` is only `279 MiB` and already ran at `~245 ms` on host; benchmark `Q5_K_M` / `Q8_0` / imatrix `Q4_K_M` on budget ARM64 cores to pick the smallest quant that passes **all 5/5 Hard Acceptance Gates**!

---

## 6. Already Completed & Hardened in This Branch (`feat/neural-bangla-engine`)

All Android Java/Kotlin/Gradle/C++ integration work is already implemented and hardened through a full Doubt-Driven adversarial review cycle (16 defects caught & fixed):

### Native C++ JNI Bridge & Prebuilt Universal `arm64-v8a` Binary
- **Source:** [`extensions/rambler-enhancements/src/main/cpp/rambler_neural_jni.cpp`](../extensions/rambler-enhancements/src/main/cpp/rambler_neural_jni.cpp)
  - Raw UTF-8 `jbyteArray` I/O `(JI[BI)[B` (prevents ART `NewStringUTF` Modified UTF-8 crash on 4-byte emojis / byte-fallback tokens).
  - 3-segment tokenization (`parse_special=false` on raw user text to block `<end_of_turn>`/`<eos>` prompt injection).
  - Thread-safe `std::unordered_map<jlong, std::shared_ptr<NeuralEngineHandle>>` registry (prevents UAF/double-free across `nativeInit`/`nativeInfer`/`nativeCancel`/`nativeFree`).
  - Epoch-based cancellation + cooperative `abort_callback` + RAII `KvPrivacyGuard` clearing KV cache immediately after every dictation.
- **Prebuilt Binary:** [`extensions/rambler-enhancements/native-payload/arm64-v8a/librambler_neural_jni.so`](../extensions/rambler-enhancements/native-payload/arm64-v8a/librambler_neural_jni.so)
  - Size: `5.5 MB` raw (`2,242,960` bytes gzipped), SHA-256: `57d55caaf71d08ec493d6e54cb0438533a3fbd98137ed349c7b717365f57275b`.
  - Verified via `llvm-readelf` & `llvm-nm`: `-march=armv8-a` universal `arm64-v8a`, `0x4000` (16 KB) `LOAD` alignment, `NEEDED` strictly `[liblog.so, libm.so, libdl.so, libc.so]` (zero `libc++_shared.so`), exports exact 4 JNI symbols (`nativeInit`, `nativeInfer`, `nativeCancel`, `nativeFree`).
  - *(Note: If diagnosing Hypothesis 2 requires changing `rambler_neural_jni.cpp`, recompile with the exact Android NDK r27c CMake flags from `run_g3_v2_all.sh` / below.)*

### Android Extension (`extensions/rambler-enhancements/`)
- **`RamblerNeuralLibraryLoader.java`:** Direct Boot `isUserUnlocked()` guard without permanent lockout, `arm64-v8a` + `Process.is64Bit()` check, lazy `RamblerNeuralPayloadMeta` check (never pins multi-MB payload class in RAM), streaming `ChunkedBase64InputStream` + `GZIPInputStream` extraction to unique `.tmp`, uncompressed SHA-256 check, Android 14+ W^X `setReadOnly()`.
- **`RamblerNeuralModelManager.java`:** Zero-config Wi-Fi/unmetered background downloader with HTTP `Range` resume, `ACTIVE_CONNECTION` + `CLEAR_GENERATION` without holding locks across I/O, decoded-path `URI.normalize()` allowlist (`github.com/muhib-karim/Rambler-Bangla/releases/download/`, `objects.githubusercontent.com`, `release-assets.githubusercontent.com`), O(1) stamp check on caller thread + async background SHA-256 verification (zero UI-thread ANR). Currently holds `MODEL_EXPECTED_SHA256 = "PENDING_RELEASE_SHA256"` (fails closed cleanly until final GGUF is published).
- **`RamblerNeuralBanglaEngine.java`:** Exact `(JI[BI)[B` JNI bridge, 3-state `AtomicInteger` task handshake (no `INFER_BUSY` lockout), 60s OOM retry cooldown, `Math.max(2, Math.min(3, cores/2))` big.LITTLE thread count, `DEFAULT_INFER_TIMEOUT_MS = 1500`, strict ordered `__P0__..__P2__` sentinel masking/unmasking, prompt-echo rejection, `<35%` truncation guard, tightened `BARE_DOMAIN_SPAN`, whitespace-preserving clause splitting.
- **`build.gradle.kts`:** `generateNeuralNativePayload` task with reproducible GZIP compression (zeroed MTIME/OS bytes), split `RamblerNeuralPayloadMeta` + `RamblerNeuralNativePayload`, wired into `preBuild`, compile/lint tasks, and `syncExtension` DEX verification.
- **`RamblerTextPipeline.java`, `RamblerAtMentionStripRuntime.java`, `RamblerEnhancementsActivity.java`, `GboardRamblerScriptFixSettings.java`:** Wired neural voice path before `GboardRamblerScriptFix.processVoice()` (guarded by `!isSensitiveOrIncognitoField`), added `onFinishInputView`/`onWindowHidden`/`onLowMemoryOrDestroy`, in-place Settings status updates, and download cancellation on toggle OFF.
- **`RamblerNeuralBanglaEngineTest.java`:** 29 JUnit 4 unit tests (note: re-run Gradle `:extensions:rambler-enhancements:testDebugUnitTest` after our `DEFAULT_INFER_TIMEOUT_MS=1500` & GZIP payload updates).

### Morphe Patches (`patches/`)
- **`RamblerSharedPatches.kt`:** Installs voice & IME lifecycle hooks (`onVoiceStart`, `onStartInputView`, `onWindowHidden`, `onFinishInputView`, `onDestroy`, `onLowMemory`, `onTrimMemory`) for `BANGLA_PHONETIC`, decouples `resolveImeLifecycleClass(requireSelectionHook = false)` from `onUpdateSelection` for `BANGLA_PHONETIC`-only builds, and uses `findSafeLeadingInsertIndex` so `invoke-*`/`move-result*` pairs are never split.
- **`RamblerBanglaPatchTest.kt`:** 6 new Dexlib2 tests covering all lifecycle hooks + `DexPool` serialization.

### Reproducible Neural Pipeline Scripts (`scripts/neural/`)
- [`scripts/neural/build_dataset_p2.py`](../scripts/neural/build_dataset_p2.py) — Zero-leakage 3-stage dataset builder (`--stage assemble --for-gemma3 --no-teacher --target-train 420000`, includes all 5 v3 fixes).
- [`scripts/neural/train_gemma3.py`](../scripts/neural/train_gemma3.py) — A100/L4 BF16 trainer with chunked masked `lm_head` + `tokenizer.model` preservation.
- [`scripts/neural/export_and_eval_g3.py`](../scripts/neural/export_and_eval_g3.py) — GGUF export, 20-sample PT↔GGUF parity, 1,516-item eval, and chunked SHA-256 manifest (**update `--outtype f16` → `--outtype f32` during Hypothesis 1 test!**).
- [`scripts/neural/score_p3_holdout.py`](../scripts/neural/score_p3_holdout.py) — 5 Hard Acceptance Gates scorer (patched with `errors="replace"`).
- [`scripts/neural/rambler_g3_cli.cpp`](../scripts/neural/rambler_g3_cli.cpp) — Host & ARM64 `llama.cpp` inference/parity/benchmark CLI.
- [`scripts/neural/step1_verify_gemma3.py`](../scripts/neural/step1_verify_gemma3.py) — Host `llama.cpp` build + tokenizer parity + ARM64 NDK benchmark bootstrapper.
- [`scripts/neural/run_g3_v3.sh`](../scripts/neural/run_g3_v3.sh) — Detached end-to-end cloud runner template.
- [`scripts/neural/eval_holdout.jsonl`](../scripts/neural/eval_holdout.jsonl) — Locked 1,516-item 8-bucket zero-leakage holdout benchmark.

---

## 7. Remaining Cloud Steps to Ship `v37.0.0`

1. **Provision fast BF16 cloud GPU (`A100` / `L4` / `H100`):**
   - Build host `llama.cpp` + `rambler_g3_cli` (`scripts/neural/step1_verify_gemma3.py`).
   - Rebuild `/content/bundle` from repo Java tables (`GboardRamblerBanglaLexiconData`, `GboardRamblerLoanTableData`, `GboardRamblerBanglishData`, `GboardRamblerScriptFix`, etc.) + HuggingFace `ai4bharat/Aksharantar` (`ben.zip`) + OPUS OpenSubtitles + OpenSLR-53 `BanglaASR` / `SKNahin/open-large-bengali-asr-data` (`--stage whisper` for speaker-disjoint ASR pairs) + Tatoeba `eng_sentences.tsv.bz2`.
2. **Train v3 (`--lr 4e-5 --epochs 2 --micro-bs 64 --eff-bs 256`) & Score PyTorch BF16 First:**
   - Run batched PyTorch BF16 evaluation on ALL `1,516` items in `scripts/neural/eval_holdout.jsonl` (~90s on A100) to confirm the trained weights pass **5/5 Hard Acceptance Gates**.
3. **Fix GGUF Conversion/Quant Parity (Section 5):**
   - Test `--outtype f32` (and `bf16`), check `llama_memory_clear` / sliding-window KV cache across sequential calls, verify `20/20` PT↔GGUF parity, and pick the smallest quantized GGUF (with `imatrix` if using `Q4_K_M`/`Q5_K_M`, or `Q8_0` if needed) that passes **all 5/5 Hard Acceptance Gates**.
   - If `rambler_neural_jni.cpp` changes during Step 3, recompile `librambler_neural_jni.so` using Android NDK r27c with baseline `-march=armv8-a`, `-DANDROID_STL=c++_static`, `-Wl,-z,max-page-size=16384`, verify `llvm-readelf`/`llvm-nm`, and replace `extensions/rambler-enhancements/native-payload/arm64-v8a/librambler_neural_jni.so`.
4. **Publish Model Release & Stamp SHA-256:**
   - Create GitHub Release tag `neural-v1` containing `rambler-gemma3-270m.gguf` (and `SHA256SUMS.txt`).
   - Stamp exact 64-hex `MODEL_EXPECTED_SHA256` into `RamblerNeuralModelManager.java`.
5. **Version Bump (`36.0.0 → 37.0.0`), Licensing Notices & Full Cloud Build/Verify:**
   - Add `llama.cpp` (MIT), `Gemma 3 270M` (Gemma Terms of Use), and `OpenSLR-53` (CC-BY-SA-4.0) to `THIRD-PARTY-NOTICES.md` and `ATTRIBUTION.md`.
   - Bump `36.0.0 → 37.0.0` consistently across `gradle.properties`, `RamblerAutoUpdater.java`, `RamblerBanglaRuntimeTest.java`, `patches-bundle.json`, `patches-list.json`, `CHANGELOG.md`, `README.md`, `docs/index.html`, `docs/banner.svg`, `docs/feature-showcase.svg`, `ATTRIBUTION.md`, `docs/README.md`, `docs/USER_GUIDE.md`, `docs/LICENSING-AUDIT.md`.
   - Run full Gradle + unit/lint/patch suite (`:extensions:rambler-enhancements:testDebugUnitTest`, `:extensions:rambler-enhancements:lintDebug`, `:extensions:rambler-enhancements:syncExtension`, `:patches:verifyGboardCapabilityWiring`, `:patches:test`, `:patches:buildAndroid`, `generatePatchesList`) + `python3 -m unittest discover -s tests/python -v` + `.github/scripts/ci_gate_selftest.sh` + `.github/scripts/url_allowlist_selftest.sh`.
   - Patch verified stock Gboard `18.5.4` (`SHA-256 0bbc448e570f4042692c850f8b5a19458e009d245c5f099bff3c0415574c2402`) with `morphe-cli` (`60/60` patches), verify `aapt2 dump badging`, DEX neural class presence, and JADX strict decompilation of `rmt` and `fqi`.
6. **PR, CI Green, Signed Release & GPU Cleanup:**
   - Open PR from `feat/neural-bangla-engine` → `main` (never push directly to `main`), wait for all CI checks green, upload `input.apk` + `patches-37.0.0.mpp` to a draft `v37.0.0` release, and run `.github/workflows/private-test-build.yml` to produce the maintainer-signed `RamblerBangla-v37.0.0-gboard-18.5.4-arm64-v8a.apk`.
   - Stop all cloud GPU sessions immediately once artifacts are verified.
