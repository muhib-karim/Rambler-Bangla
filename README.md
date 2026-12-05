<p align="center"><img src="docs/banner.svg" alt="Rambler Bangla v37.0.0: Offline Gemma 3 270M Neural Bangla Engine &amp; 60-patch Morphe suite for Gboard 18.5.4" width="100%"></p>

<h3 align="center">Dictate in Bangla. Get Bangla. Offline Gemma 3 270M neural correction + 60 Morphe patches for Gboard 18.5.4.</h3>

<p align="center">
  Speak Bangla, English, or both in one sentence — and get accurate Bengali Unicode automatically on-device with <b>zero API keys</b>. Powered by a fine-tuned <b>Gemma 3 270M</b> model over universal 16 KB-aligned <code>arm64-v8a</code> <code>llama.cpp</code> JNI, built on <b>Morphe 2.1</b> for Gboard 18.5.4 with <b>Auto-Learn From Fixes</b>, opt-in <b>SwiftKey Mode</b>, personalized <code>@mention</code> / email / digit strip suggestions, Hex waveforms, and SHA-256 verified in-app updates.
</p>

<p align="center">
  <a href="https://github.com/muhib-karim/Rambler-Bangla/releases/latest"><img src="https://img.shields.io/github/v/release/muhib-karim/Rambler-Bangla?style=for-the-badge&color=F6B13E&labelColor=071222" alt="Latest release"></a>
  <a href="https://morphe.software/add-source?github=muhib-karim/Rambler-Bangla&name=Rambler%20Bangla&app=com.google.android.inputmethod.latin&appName=Gboard"><img src="https://img.shields.io/badge/Morphe-Add%20Patch%20Source-4285F4?style=for-the-badge&logo=android&logoColor=white" alt="Add Source to Morphe"></a>
  <a href="https://muhib-karim.github.io/Rambler-Bangla/"><img src="https://img.shields.io/badge/Website-GitHub%20Pages-2D6FA3?style=for-the-badge" alt="Project Website"></a>
</p>

<p align="center">
  <a href="https://github.com/muhib-karim/Rambler-Bangla/actions/workflows/ci.yml"><img src="https://github.com/muhib-karim/Rambler-Bangla/actions/workflows/ci.yml/badge.svg" alt="CI"></a>
  <a href="https://github.com/muhib-karim/Rambler-Bangla/actions/workflows/tests.yml"><img src="https://github.com/muhib-karim/Rambler-Bangla/actions/workflows/tests.yml/badge.svg" alt="Static test suite"></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/muhib-karim/Rambler-Bangla" alt="Licence: GPL-3.0"></a>
  <img src="https://img.shields.io/badge/Offline%20Neural-Gemma%203%20270M%20GGUF-8BE3A8?labelColor=071222" alt="Offline Gemma 3 270M GGUF">
  <img src="https://img.shields.io/badge/Gboard-18.5.4%20arm64--v8a%2016KB-0B1F3B" alt="Targets Gboard 18.5.4">
  <img src="https://img.shields.io/badge/Morphe%20Patches-60%20Included-F6B13E" alt="60 Morphe patches">
</p>

<p align="center">
  <a href="#install"><b>Install</b></a> ·
  <a href="#3-keyboard-bangla-dictation"><b>3-Keyboard Setup</b></a> ·
  <a href="#offline-neural-bangla-engine"><b>Neural Benchmarks</b></a> ·
  <a href="#features"><b>Features</b></a> ·
  <a href="#where-settings-live"><b>Settings Map</b></a> ·
  <a href="#how-it-works"><b>Architecture</b></a> ·
  <a href="#faq"><b>FAQ</b></a> ·
  <a href="#credits-and-licence"><b>Credits</b></a>
</p>

---

## Live Neural Correction Examples (`v37.0.0`)

Real on-device outputs from [`rambler-gemma3-270m.gguf`](https://github.com/muhib-karim/Rambler-Bangla/releases/tag/neural-v1) (`imatrix Q5_K_M` + `Q8_0` embeddings, `247.98 MiB`, `20/20` PyTorch BF16 ↔ GGUF parity):

| Active Keyboard / Mode | Raw Voice / ASR Input | Rambler Bangla Output |
| --- | --- | --- |
| **`বাংলা` (Mode 0 · Pure Bangla)** | `ami ajj সকালে বাড়ি jabo.` | `আমি আজ সকালে বাড়ি যাব।` |
| **`বাংলা` (Mode 0 · Calendar context)** | `পৌষ মাজ, ফাল্গুন মাজ, চৈত্র মাজ।` | `পৌষ মাস, ফাল্গুন মাস, চৈত্র মাস।` |
| **`বাংলা` (Mode 0 · False-positive trap)** | `দাঁত মাজ ভালো করে।` | `দাঁত মাজ ভালো করে।` *(preserved)* |
| **`abc → বাংলা` (Mode 1 · Mixed)** | `kal aamaar office এ meeting ache।` | `কাল আমার office এ meeting আছে।` |
| **`abc → বাংলা` (Mode 1 · Mixed)** | `আমি ajj online class karbo.` | `আমি আজ online class করব।` |
| **`English (US)` (Bypass)** | `ami bhalo achi` | `ami bhalo achi` *(untouched)* |

---

## Install

Both options install **Rambler Bangla** side-by-side alongside stock Gboard (`com.aidev2024.ramblerbangla`) with its own `র` icon:

- **Option A — Official Release APK (Fastest):** Download `RamblerBangla-v37.0.0-gboard-18.5.4-arm64-v8a.apk` from the **[Latest Release](https://github.com/muhib-karim/Rambler-Bangla/releases/latest)** and install it. Signed consistently by the maintainer certificate (`679cfdec...`) so **Settings → About → App updates** can download, `SHA256SUMS.txt`-verify, and install future updates in 1 tap.
- **Option B — Self-Patch with Morphe:** Install [Morphe Manager](https://morphe.software), tap **[Add Patch Source to Morphe](https://morphe.software/add-source?github=muhib-karim/Rambler-Bangla&name=Rambler%20Bangla&app=com.google.android.inputmethod.latin&appName=Gboard)** (or paste `https://raw.githubusercontent.com/muhib-karim/Rambler-Bangla/main/patches-bundle.json`), pick official Gboard `18.5.4.993608717-release-arm64-v8a`, choose your patches, and tap **Patch**. *(Or patch on desktop with `morphe-cli` using `patches-37.0.0.mpp` from Releases.)*

> **Zero-config Offline Neural Model (`neural-v1`):** Once `v37.0.0` is running on Wi-Fi, it automatically downloads, HTTP-Range-resumes, and SHA-256-verifies `rambler-gemma3-270m.gguf` (`247.98 MiB`) in the background from [`neural-v1`](https://github.com/muhib-karim/Rambler-Bangla/releases/tag/neural-v1) — no API keys or manual files needed. Until download finishes (or if disabled), dictation falls back fail-closed to the built-in 144,346-word heuristic orthography engine.

---

## 3-Keyboard Bangla Dictation

1. Enable **Rambler Bangla** in Android **System → Languages & input**.
2. Open **Rambler Bangla → Settings → Languages → Add keyboard** and keep only these **3 keyboards** (`Bangla (Latin)` is not needed):
   - **`English (US)`** → `QWERTY`
   - **`বাংলা (বাংলাদেশ)`** → `বাংলা`
   - **`বাংলা (বাংলাদেশ)`** → `abc → বাংলা`
3. Open **Rambler Bangla → Settings → Voice typing** and turn on **Rambler+**.

| Active Keyboard | Mode | What You Speak → What You Get |
| --- | --- | --- |
| **`English (US)`** | **English / Phonetic Latin Bypass** | Completely bypassed. Stays strictly in English / phonetic Latin even if you speak Bangla (`ami bhalo achi`). |
| **`বাংলা (বাংলাদেশ)` — `বাংলা`** | **Mode 0 (`০-৯`) / Mode 2 (`0-9`) Pure Bangla** | Fluent Bengali Unicode (`আমি ভালো আছি।`), guarded by a Mode-0/2 Bengali-only vocab sampler that prevents out-of-script hallucinations while converting loanwords naturally. |
| **`বাংলা (বাংলাদেশ)` — `abc → বাংলা`** | **Mode 1 — True Mixed Bangla + English** | Spoken Bangla words & clauses come out in **বাংলা** while English words, brands, acronyms & ASCII digits stay in **English** inside the **same sentence**. |

---

## Offline Neural Bangla Engine

<p align="center">
  <img src="docs/neural-benchmark.svg" alt="Rambler Bangla v37.0.0 1,516-item holdout accuracy and error collapse benchmarks" width="100%" />
</p>

Evaluated across all **1,516 zero-leakage holdout items** in [`scripts/neural/eval_holdout.jsonl`](scripts/neural/eval_holdout.jsonl) on the shipped `rambler-gemma3-270m.gguf` (`20/20` PyTorch BF16 ↔ GGUF parity, `28/28` JNI tokenization parity). Full training, parity root-cause, and 5-quant sweep report: [`docs/NEURAL_BANGLA_ENGINE.md`](docs/NEURAL_BANGLA_ENGINE.md).

| Holdout Bucket | Items | Exact Match | CER (vs Source) | WER (vs Source) | Preservation |
| --- | ---: | ---: | ---: | ---: | --- |
| **Real User Dictations (`eval_user_real`)** | 25 | **96.00%** (24/25) | **0.08%** (28.28%) | **0.45%** (42.99%) | **100%** EN · **100%** Sentinels |
| **Clean Bangla (`eval_bn_clean`)** | 275 | **99.27%** (273/275) | **0.02%** (0.00%) | **0.08%** (0.00%) | Minimal over-correction |
| **Noisy Bangla (`eval_bn_noisy`)** | 275 | **58.91%** | **2.44%** (36.22%) | **6.08%** (47.08%) | **-93.3%** CER reduction |
| **Mixed Clean (`eval_mixed_clean`)** | 78 | **100.00%** (78/78) | **0.00%** (0.00%) | **0.00%** (0.00%) | **100%** English preserved |
| **Mixed Noisy (`eval_mixed_noisy`)** | 78 | **66.67%** | **2.28%** (29.16%) | **4.43%** (41.61%) | **99.21%** EN · **-89.4%** WER |
| **Pure English (`eval_pure_english`)** | 200 | **99.50%** (199/200) | **0.01%** (0.00%) | **0.13%** (0.00%) | **99.87%** EN · 0 loops |
| **False-Positive Traps (`eval_fp_traps`)** | 85 | **100.00%** (85/85) | **0.00%** (0.00%) | **0.00%** (0.00%) | **100%** Idioms & Sentinels |
| **OpenSLR-53 Whisper (`eval_openslr_whisper`)** | 500 | **13.20%** | 16.97% (16.34%) | **47.17%** (54.84%) | **-7.67 pts** WER drop |

---

## Features

<p align="center">
  <img src="docs/feature-showcase.svg" alt="Rambler Bangla v37.0.0 feature overview poster" width="100%" />
</p>

| Feature | What It Gives You Every Day |
| --- | --- |
| **Offline Neural Bangla Engine (`v37.0.0`)** | Fine-tuned `gemma-3-270m-it` running 100% locally via universal baseline `-march=armv8-a`, 16 KB-aligned `llama.cpp` JNI (`librambler_neural_jni.so`), zero-config Wi-Fi auto-download (`neural-v1`), Mode-0/2 Bengali-only vocab guard, `__P0__..__P2__` sentinel masking for URLs/emails/handles/emoji, and instant fail-closed fallback to the 144,346-word orthography engine & 160,000-bigram Context LM. |
| **Auto-Learn From Fixes** | Opt-in learner (off by default) that notices consistent repeated manual edits after dictation (two identical corrections, zero contradictions), adds words to your voice dictionary (500-word safety limit), and applies your learned fixes automatically. |
| **SwiftKey Mode (All Off by Default)** | Opt-in migration tools under **Patches → Keyboard**: suggestion-strip Shift case cycling (`word` → `Word` → `WORD`, double-tap Caps Lock untouched), smart space trim before punctuation, text & clipboard shortcuts, and on-device typing stats. |
| **Instant `@Mention`, Email & Digit Strip** | Learns `@handles` (`@username`), `@domains`, full emails (`42alex@example.com`), and digit-starting IDs on-device — typing `4` surfaces matching entries right on Gboard's native strip (matching AMOLED, Material You, Frosted Glass & Custom Themes). |
| **Hex Waveforms & Dictation Haptics** | Smooth Hex Dot Scope, Hex Android Wave, and Gboard Default styles across Android 10–16 (hosted on Android 10–12 as well as Android 13+), plus optional subtle start/stop haptics. |
| **Drag-to-Reorder Clipboard & Power Tools** | Permanent 4-direction tap-and-hold clipboard reordering, quick-paste chip, Web Clipboard + image sync, LAN FTP server, inline Calculator, OCR, AI Writing Tools, Custom Themes, Frosted Glass, AMOLED Dark toggle, and Hide launcher icon. |
| **One-Tap Backup & SHA-256 Auto-Updater** | Export and restore all settings, per-app rules, snippets, Find & Replace rules, Auto-Learn fixes, `@mentions`, SwiftKey shortcuts, and dictionary words via JSON/ZIP, plus cancellable 1-tap `SHA256SUMS.txt`-verified updates under **Settings → About → App updates**. |

<details>
<summary><b>Browse all 60 included Morphe patches (Gboard 18.5.4)</b></summary>

- **Rambler Bangla (4 patches):** `At-Mention & Email Strip Suggestions`, `Clipboard Drag-to-Reorder`, `Rambler Bangla Lite Script Policy`, `Rambler Bangla Phonetic & Multilingual Engine`
- **Dutch App Patches / `nl-morphe-patches` Ports (3 patches):** `AMOLED Dark Keyboard`, `Hidden Flags Override`, `Rambler Toolbar & Revert Extras`
- **Rambler Enhancements (7 patches):** `Rambler App Context`, `Rambler Contact Names`, `Rambler Cursor-Aware Editing`, `Rambler Custom Instructions`, `Rambler Personal Dictionary`, `Rambler Productivity Tools`, `Rambler Waveform Animation`
- **Gboard Patches / GboardWu (46 patches):** `AI Writing Tools`, `Access Points menu style`, `Add Gboard Signature Bypass`, `Advanced Voice Typing`, `Backup & Restore`, `Change emoji size`, `Clipboard Custom Character Limit`, `Clipboard Enhancements`, `Close Proactive Suggestions`, `Custom Symbols`, `Custom Theme`, `Developer options`, `Dictionaries & Predictions`, `Emojis, stickers & GIFs Tab Order`, `Enable Inline Autofill Suggestions`, `Enable OCR / Scan Text`, `Enable accessibility layout`, `Enable cursor trackpad mode`, `Enable split keyboard`, `English QWERTY Up-Flick Uppercase`, `FTP Server`, `Floating Web Search`, `Frosted Glass`, `G Logo on Spacebar`, `Grammar Checker`, `Incognito Mode Toggle`, `Inline Suggestions`, `Key Shape Selection`, `Keypress Vibration Intensity Control`, `Latin Globe Key Ignore Interval`, `Long-Press Editing Shortcuts`, `Package Rename` (`com.aidev2024.ramblerbangla`), `Quick Insert`, `Rounded Keyboard Panel`, `Settings Homepage Override`, `Shift + Backspace Forward Delete`, `Simple Calculator`, `Swipe Down to Dismiss Keyboard`, `Swipeable Custom Top Row`, `Toolbar Editing Buttons`, `Top Toolbar Item Count`, `Use Bluetooth Microphone`, `Web Clipboard`, `Zhuyin Bottom Row Key Sizes`, `Zhuyin Quick Traditional/Simplified Toggle`, `Zhuyin Slide Input` — see [`patches-list.json`](patches-list.json) for full descriptions and compatibility.

</details>

---

## Where Settings Live

| Settings Menu | What You Configure There |
| --- | --- |
| **Settings → Patches → Keyboard** | **AMOLED Dark Keyboard (#000000)** (default OFF), **SwiftKey Mode** (all switches OFF by default), **@Mention, Email & Digit Strip**, **Hide launcher icon**, **Appearance & Theme**, **Layout & Toolbar**, and **Typing Tools & Gestures** |
| **Settings → Patches → Voice & Smart Input** | **AI & Voice Input** (AI Writing Tools, Advanced Voice Typing, Bluetooth Mic) & **Language Models** |
| **Settings → Patches → Clipboard & Sharing** | **Drag-to-reorder clips**, **Quick-paste clipboard chip**, Web Clipboard + image sync, and **LAN FTP Server** |
| **Settings → Patches → System & Preferences** | **Patch UI Language**, **Settings Style**, **Backup & Restore** (full bundle), and **Developer Options** |
| **Settings → Voice typing → Rambler Enhancements** | **Offline Neural Bangla Engine** status/toggle, Bangla script & Bengali numeral (`০-৯`) toggles, **Hex Waveforms**, **Instructions & per-app rules**, **Dictation & reliability** (`250 ms` rotation grace), **Dictation Haptics**, **Voice actions / snippets / replace**, **Voice dictionary + Auto-Learn From Fixes + Contact names**, **Dictation stats & history**, and **JSON Backup** |
| **Settings → About → App updates** | **Auto-check for updates** toggle and **Check for updates now** (`SHA256SUMS.txt`-verified 1-tap install with Cancel support) |

---

## How it works

```mermaid
flowchart LR
    APK[/"Stock Gboard APK<br/>(18.5.4 Morphe · 18.3.1 Legacy)"/] --> G
    PROF[("SHA-256 Fingerprints &amp;<br/>Dynamic Target Bindings")] --> G
    G["1 · Fingerprint guard<br/>hash sweep · method anchors · dataflow trace"]
    G -->|exact match| P["2 · Smali patch<br/>Morphe 2.1 bytecode &amp; resource patches (60)"]
    G -. any miss .-> STOP(["FAIL-CLOSED ABORT · no output written"])
    JAVA["Neural JNI &amp; Policy Runtime<br/>(Gemma-3-270M llama.cpp · 144k Lexicon · GboardWu)"] -->|Gradle / d8| R
    P --> R["3 · Policy runtime<br/>conflict-free .rve / sharded 16 KB arm64 JNI"]
    R --> V["4 · Verify<br/>apksigner · zipalign · lint · JADX · CI"]
    V --> OUT[/"Signed APK<br/>maintainer key or your key"/]
```

Every patcher path verifies exact SHA-256 fingerprints, method signatures, and register dataflow before touching a single instruction — aborting cleanly with no partial output on any unsupported build. Full technical details live in [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) and [`docs/NEURAL_BANGLA_ENGINE.md`](docs/NEURAL_BANGLA_ENGINE.md).

---

## Safety: fail-closed by design

- **Exact target or nothing:** Unsupported Gboard builds fail closed with zero partial output.
- **No double patching:** Already-patched targets are rejected cleanly.
- **Hash-only fingerprints:** Profiles store SHA-256 digests and minimal anchors — never proprietary prompt text, APKs, DEX files, or signing keys.
- **Strict password & incognito isolation:** Neural inference, script conversion, Auto-Learn tracking/application, `@mention` learning/suggestions, typing stats, dictation stats, and local dictation history never run inside password, PIN, OTP, or incognito fields (`EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING` / password variations). Native `llama.cpp` KV memory is cleared via RAII immediately after every utterance.
- **Zero telemetry & strict HTTPS allowlists:** No analytics or text uploads exist. Both the toggleable in-app updater and the Wi-Fi neural model downloader talk exclusively to official `github.com/muhib-karim/Rambler-Bangla` release URLs (plus GitHub CDN redirects checked on every hop) and abort unless SHA-256 matches. Security reports: [`SECURITY.md`](SECURITY.md).

---

## Device-free CI

[`ci.yml`](.github/workflows/ci.yml) runs on every push and pull request; [`tests.yml`](.github/workflows/tests.yml) runs the static fixture suite independently.

| Suite | What It Verifies |
| --- | --- |
| **144 Python unit tests** (`tests/python/`, stdlib only) | Patcher helpers, AXML UTF-16 safety, lexicon/loanword/LM table sync, release metadata & version parity (`test_release_metadata.py`), README/Pages integrity (`test_docs_homepage.py`), workflow SHA-pinning, and privacy/hygiene guards |
| **Static suite, 22 checks** (`tests/run_tests.sh`) | 51 JVM policy assertions, synthetic zero-Google fixture APK build, end-to-end hook verification, fail-closed negative tests (exit 2 with no output), v2 signing, astral-label rename round-trip, and `scripts/verify_apk.sh` |
| **Morphe & Android Extensions** (`./gradlew ...`) | `:patches:verifyGboardCapabilityWiring`, **323 `:patches:test`** checks, `:extensions:calculator:testDebugUnitTest`, `:extensions:extension:testDebugUnitTest` (`advancedvoice.*`, `rambler.*`, `swiftkey.*`), `:extensions:rambler-enhancements:testDebugUnitTest` (including 29 neural engine tests) + `lintDebug`, `:patches:buildAndroid`, and `generatePatchesList` |
| **Android 15 KVM Emulator Smoke Test** (`android-smoke.yml`) | Manual workflow testing real ART `cmd package compile -m verify -f` verification and live IME startup |

---

## Build from source

Requirements: **JDK 21**, **Android SDK** (`platforms;android-35`, `platforms;android-36`, `build-tools;35.0.0`, `build-tools;36.0.0`), **Python 3.11+**, and GitHub Packages read credentials (`GITHUB_ACTOR` + `GITHUB_TOKEN`) for `app.morphe.patches:2.1.0`.

```bash
git clone https://github.com/muhib-karim/Rambler-Bangla.git
cd Rambler-Bangla

# Fast local checks (stdlib Python + CI guards)
python3 -W default -m unittest discover -s tests/python -v
bash .github/scripts/ci_gate_selftest.sh && bash .github/scripts/url_allowlist_selftest.sh

# Full Morphe bundle & Android extensions build
./gradlew --no-daemon \
  :extensions:extension:syncExtension \
  :extensions:calculator:testDebugUnitTest \
  :extensions:calculator:syncExtension \
  :extensions:rambler-enhancements:testDebugUnitTest \
  :extensions:rambler-enhancements:lintDebug \
  :extensions:rambler-enhancements:syncExtension \
  :patches:verifyGboardCapabilityWiring \
  :patches:test \
  :patches:buildAndroid \
  generatePatchesList
```

Legacy Gboard `18.3.1` standalone smali instructions live in [`docs/USER_GUIDE.md`](docs/USER_GUIDE.md#legacy-gboard-1831-standalone-patcher).

---

## Official releases & source-only repository

This **git repository is strictly source-only** — it contains zero APKs, DEX dumps, `.gguf` weights, or signing keys.

On **GitHub Releases**, each release publishes:
1. `RamblerBangla-v<version>-gboard-18.5.4-arm64-v8a.apk` — maintainer-signed convenience APK (`679cfdec...`) consumed by the SHA-256-verified in-app updater.
2. `patches-<version>.mpp` — for users patching an official Gboard `18.5.4` APK via Morphe Manager or Morphe CLI with their own key.
3. `SHA256SUMS.txt` — cryptographic checksums checked before any in-app update installs.
4. Separate [`neural-v1`](https://github.com/muhib-karim/Rambler-Bangla/releases/tag/neural-v1) model release — hosts `rambler-gemma3-270m.gguf` (`247.98 MiB`) + `SHA256SUMS.txt` for automatic Wi-Fi downloads.

**Legal notice:** Rambler Bangla is an independent open-source project and is **not affiliated with Google LLC**, Microsoft SwiftKey, or the Morphe project. Gboard is a trademark of Google LLC used solely to identify compatibility. Provided under GNU GPL v3.0 without warranty (see [`LICENSE`](LICENSE) and [`docs/LICENSING-AUDIT.md`](docs/LICENSING-AUDIT.md)).

---

## FAQ

**How does the offline Neural Bangla Engine install its model?**
Automatically over Wi-Fi once `v37.0.0` is installed. It downloads `rambler-gemma3-270m.gguf` (`247.98 MiB`) from [`neural-v1`](https://github.com/muhib-karim/Rambler-Bangla/releases/tag/neural-v1) with HTTP Range resume, verifies GGUF magic bytes and SHA-256, and runs 100% locally. While downloading or if disabled, your dictation uses the built-in heuristic orthography engine automatically.

**How do I update Rambler Bangla without losing my dictionary or rules?**
Open **Settings → About → App updates** and tap **Check for updates now** (or enable **Auto-check for updates**). Downloads verify against `SHA256SUMS.txt` and update in-place while keeping your settings and learned words. You can also export a JSON/ZIP backup anytime under **Rambler Enhancements → Backup & restore (.json)** or **Patches → System & Preferences → Backup & Restore**.

**Do I need `Bangla (Latin)` enabled for voice typing?**
No. Keeping just **`English (US)`**, **`বাংলা (বাংলাদেশ)` (`বাংলা`)**, and **`বাংলা (বাংলাদেশ)` (`abc → বাংলা`)** covers all three dictation modes cleanly.

**Can I hide the launcher icon or toggle AMOLED Dark black (#000000)?**
Yes — both toggles live under **Settings → Patches → Keyboard**. **AMOLED Dark Keyboard** defaults to OFF so Gboard's Material You dark theme keeps its default contrast until you choose to enable it.

**Why does an in-app update take 20–30 seconds after tapping Update?**
Android verifies and optimizes the ~92 MB full keyboard package in the background before switching keyboards back in. Let it finish before opening Settings.

---

## Roadmap

- **Latest Release — [`v37.0.0`](https://github.com/muhib-karim/Rambler-Bangla/releases/tag/v37.0.0) (2026-12-05):** Offline on-device **Rambler Neural Bangla Engine** (`unsloth/gemma-3-270m-it`, `imatrix Q5_K_M` + `Q8_0` embeddings, `247.98 MiB` via universal `-march=armv8-a` 16 KB-aligned `llama.cpp` JNI), zero-config Wi-Fi auto-download from [`neural-v1`](https://github.com/muhib-karim/Rambler-Bangla/releases/tag/neural-v1) with SHA-256 verification and fail-closed fallback, Mode-0/2 Bengali-only vocab guard, sentinel masking, and `20/20` PyTorch BF16 ↔ GGUF parity. Full history: [`CHANGELOG.md`](CHANGELOG.md).
- **Next:** Track Gboard `18.8.x` once upstream targets stabilize (`Lwim → Lauco`), explore optional on-demand offline speech ASR (`sherpa-onnx` + IndicConformer/Parakeet), and expand physical-device latency & regression testing.

---

## Links

| Where | What |
| --- | --- |
| [Website](https://muhib-karim.github.io/Rambler-Bangla/) | Interactive zero-JS project homepage (GitHub Pages) |
| [Morphe Add Source](https://morphe.software/add-source?github=muhib-karim/Rambler-Bangla&name=Rambler%20Bangla&app=com.google.android.inputmethod.latin&appName=Gboard) | One-click Morphe Manager registration |
| [Releases](https://github.com/muhib-karim/Rambler-Bangla/releases) &amp; [`CHANGELOG.md`](CHANGELOG.md) | Signed APKs, `.mpp` bundles, `neural-v1` GGUF, `SHA256SUMS.txt`, and changelog |
| [`docs/NEURAL_BANGLA_ENGINE.md`](docs/NEURAL_BANGLA_ENGINE.md) | Gemma-3-270M training, parity fix, 5-quant sweep & universal JNI architecture |
| [`docs/USER_GUIDE.md`](docs/USER_GUIDE.md) | Setup, 3-keyboard dictation, troubleshooting & legacy 18.3.1 CLI |
| [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) | Morphe 2.1 extensions, neural + orthography pipeline & fail-closed design |
| [`docs/SIDE-BY-SIDE.md`](docs/SIDE-BY-SIDE.md) | Side-by-side package ID (`com.aidev2024.ramblerbangla`) details |
| [`docs/RELEASING.md`](docs/RELEASING.md) &amp; [`docs/LICENSING-AUDIT.md`](docs/LICENSING-AUDIT.md) | Release checklist and third-party license compliance |
| [`CONTRIBUTING.md`](CONTRIBUTING.md) &amp; [`SECURITY.md`](SECURITY.md) | Pull request guide, private security reporting & [`CODE_OF_CONDUCT.md`](CODE_OF_CONDUCT.md) |

---

## Credits and licence

Rambler Bangla integrates, modifies (GNU GPL v3.0 §5a), and credits:

- **[Gboard Patches / GboardWu](https://github.com/jasonwu1994/Gboard-patches)** by `@jasonwu1994` (GPL-3.0, v4.6.0 `ac288df`)
- **[Gboard Rambler Enhancements](https://github.com/abotmaker/gboard-rambler-enhancements)** by `@abotmaker` (GPL-3.0, v1.3.8 `e1e7406`)
- **[`nl-morphe-patches`](https://gitlab.com/johninnld/nl-morphe-patches)** by `@johninnld` (GPL-3.0, `f5607c15`)
- **[Hex by Anomaly](https://github.com/anomalyco/hex)** (MIT), **[QuickJS-NG](https://github.com/quickjs-ng/quickjs)** (MIT), **[llama.cpp](https://github.com/ggml-org/llama.cpp)** (MIT), **[Gemma 3 270M](https://ai.google.dev/gemma/terms)** (Gemma Terms of Use), **[PixelBoard](https://github.com/Akshayykadam/PixelBoard)** (GPL-3.0), **[Morphe](https://morphe.software)** (GPL-3.0 + §7c in [`NOTICE`](NOTICE)), **smali/baksmali** (BSD)
- **Linguistic corpora & dictionaries:** Avro Keyboard (MPL-2.0), CMU Pronouncing Dictionary (BSD, [`NOTICE-cmudict.txt`](NOTICE-cmudict.txt)), AI4Bharat Aksharantar (CC-BY-4.0), OpenBangla Dictionary (GPL-3.0), LibreOffice `bn_BD` (GPL-2.0+/LGPL/MPL), HermitDave FrequencyWords (MIT/CC-BY-SA), OPUS OpenSubtitles, Leipzig Corpora Collection (`ben_wikipedia_2021_300K`, CC-BY-4.0), OpenSLR-53 Bengali ASR (CC-BY-SA-4.0)

Full notices: [`ATTRIBUTION.md`](ATTRIBUTION.md), [`THIRD-PARTY-NOTICES.md`](THIRD-PARTY-NOTICES.md), [`NOTICE`](NOTICE), and [`LICENSE`](LICENSE). Not affiliated with Google LLC, Microsoft SwiftKey, or Morphe.
