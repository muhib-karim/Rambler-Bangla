# Architecture

Rambler Bangla runs two complementary tracks built around the same **fail-closed** contract:

1. **Primary `v37.x` Morphe 2.1 Suite (`patches/`, `extensions/` — Gboard `18.5.4`)** — 60 composable Kotlin/Dexlib2 patches plus 3 `.rve` Java extensions (`gboard-patches.rve`, `calculator.rve`, `rambler-enhancements.rve`).
2. **Legacy Standalone Smali Track (`standalone-patcher/`, `extension-src/` — Gboard `18.3.1`)** — hash-verified Python smali patcher and pure-Java policy runtime.

## Contents

- [Morphe 2.1 Suite (`patches/` & `extensions/`)](#morphe-21-suite-patches--extensions)
- [Bangla Voice & Orthography Pipeline](#bangla-voice--orthography-pipeline)
- [Fail-Closed Safety & Privacy Architecture](#fail-closed-safety--privacy-architecture)
- [CI & Verification Suites](#ci--verification-suites)
- [Legacy Gboard 18.3.1 Standalone Pipeline](#legacy-gboard-1831-standalone-pipeline)

---

## Morphe 2.1 Suite (`patches/` & `extensions/`)

- **`patches/` (Kotlin / Dexlib2):**
  - Target binding & capability wiring (`patches/verifyGboardCapabilityWiring`, `patches/src/main/resources/gboard/gboard-port-product-catalog.json`) ensure hooks resolve exact Gboard 18.5.4 targets before generating bytecode.
  - Combines Rambler Bangla patches (`RamblerBanglaPatches.kt`, `NlMorpheGboardPatches.kt`) with `Gboard-patches` (`v4.6.0`, 46 patches including Rambler battery/rotation fixes) and `gboard-rambler-enhancements` (`v1.3.8`, 7 patches + dynamic bytecode resolver).
  - Packages `patches-<version>.mpp` and generates `patches-list.json` (`60` patches).
- **`extensions/extension/` (`gboard-patches.rve`):**
  - Hosts Gboard UI/feature runtimes, `Patches` settings UI (`GboardPatchesSettingsActivity`), shared preferences bridge (`GboardRamblerKeyboardPrefs`), `SwiftKey Mode` (`GboardSwiftKeyRuntime`, `GboardSwiftKeySettings`, `GboardSwiftKeyTypingStats`), Rambler battery/rotation stock policies, and full bundle export/import (`GboardMigrationBundle`, `GboardMigrationCoordinator`).
- **`extensions/rambler-enhancements/` (`rambler-enhancements.rve`):**
  - Hosts the 3-mode deterministic Bengali orthography, phonetic decoder, compound English G2P & `RBLM v2` skip-bigram Context LM engine (`GboardRamblerScriptFix`, `GboardRamblerSentenceLang`, `GboardRamblerBanglaNormalizer`, `GboardRamblerBanglaLexicon`, `GboardRamblerBanglaLM`, `GboardRamblerLoanSpell`, `GboardRamblerEnglishG2P`), Auto-Learn From Fixes (`RamblerLearnedFixes`, `RamblerLearnedFixesTracker`), `MUSE_STATS` & Contacts biasing bridges (`RamblerMuseStatsBridge`, `RamblerContactsRuntime`), native strip integration (`RamblerAtMentionStore`, `RamblerAtMentionStripRuntime` for `@mentions`, `/commands`, emails & digits, `RamblerSwiftKeyStripCase`, `RamblerSwiftKeyShortcutsStore`), atomic two-phase image clipboard reorder (`RamblerClipboardReorderRuntime`), Hex waveforms (API 33+ and legacy API 29–32 host), Dictation Haptics (`RamblerDictationHaptics`), `5 MB`-capped portable JSON Backup/Restore (`RamblerBackupManager`), single-flight depth-safe SHA-256 GitHub updater (`RamblerAutoUpdater`), and `RamblerEnhancementsActivity` (with section back stack and Hub update banner).
- **`extensions/calculator/` (`calculator.rve`):**
  - Standalone inline calculator keyboard extension.

---

## Bangla Voice & Orthography Pipeline

```text
Mic tap / Keyboard change
  └─ syncActiveGboardKeyboard() ──► GboardRamblerScriptFix + GboardRamblerLiteScriptRuntime
        ├─ English (US) / bn-Latn ─► Keep English / phonetic Latin untouched
        ├─ বাংলা (bn-BD / bn-IN)   ─► Live Gemini Bangla Academy prompt + Pure Bangla commit path
        └─ abc → বাংলা (bn-XU)     ─► Live Mixed prompt + clause-aware sentence classifier

Voice commit (RamblerTextPipeline.processCommitText)
  ├─ 1. Sensitive/incognito guard (EditorInfo password / IME_FLAG_NO_PERSONALIZED_LEARNING)
  ├─ 2. GboardRamblerScriptFix.processVoice() (100% offline, <5 ms, zero hallucinations)
  │     ├─ Protected spans (#hashtags, @handles, TLD-verified URLs, emails, times like 5pm, alphanumeric codes like V37.1.0/500mg/mp3)
  │     ├─ GboardRamblerSentenceLang (Pure vs Mixed clause boundary classifier, English-heavy clause & ALL-CAPS acronym guard, 25,074 Banglish entries, Mixed -i/-o/ta/er enclitics)
  │     ├─ GboardRamblerLoanSpell + GboardRamblerEnglishG2P + GboardRamblerPhoneticDecoder
  │     │     (overrides + 20,607 CMUdict-consonant-verified loanwords + contractions + beam decoder + derivational/compound English G2P)
  │     └─ GboardRamblerBanglaNormalizer + GboardRamblerBanglaLexicon + GboardRamblerBanglaLM (RBLM v2)
  │           (150,230 words incl. Bangladeshi colloquial verbal paradigms; L1–L4 + voicing + calendar + verb-জে/অ্যাজ/ংএর context repair;
  │            32,768-word / 160,000-bigram + 64,000-skip-bigram Context LM [725 KB gz]; 63 BanglaBERT-calibrated homophone groups + 2-best Viterbi;
  │            curated loanword & user-dictionary guards; Bengali dari, numbered-list dot guard & Pure Bangla ০-৯ numerals)
  ├─ 3. transformText() ──► Voice Snippets ──► Auto-Learn Fixes (manual Find/Replace wins; ReDoS nested-quantifier guard) ──► Find/Replace
  └─ 4. Non-sensitive only ──► DictationStats (Unicode cluster WPM) + Local History + Direct-Boot-safe async pending dict flush
```

- **Lexicon generation:** `scripts/build_bangla_lexicon.py` deterministically compiles OpenBangla + LibreOffice `bn_BD` + HermitDave FrequencyWords into `150,230` valid words (`89,851` stems + `60,379` generated productive nominal & Bangladeshi colloquial verbal inflections) plus `29,724` spoken frequency entries.
- **Loanword & Banglish generation:** `scripts/build_bangla_loan_and_phonetic.py` and `data/loanspell/gen_java.py` compile CMUdict-consonant-verified + Aksharantar data deterministically (`20,607` loanwords + `25,074` Shift-free Banglish entries).
- **Context LM (`RBLM v2`) generation:** `scripts/build_bangla_context_lm.py` compiles `16.68M` blended Bengali tokens from OPUS OpenSubtitles (`v2018` + `v2024`), Leipzig `ben_wikipedia_2021_300K`, and clean Bangladeshi spoken transcripts (`OpenSLR-53`, CC-BY-SA 4.0) strictly against the `150,230`-word lexicon into `GboardRamblerBanglaLMData.java` (`32,768` words, `160,000` quantized bigrams + `64,000` distance-2 skip-bigrams, `725 KB` gzip, pure Java).

---

## Fail-Closed Safety & Privacy Architecture

- **Patch time & bytecode safety:** SHA-256 fingerprint sweeps, exact anchor/register traces, register-bound checks (`3..16` draw / `4..16` requestCandidates / `>=3` handleEvent, `invoke-static/range` for `>15` and text-candidate hooks), and non-static method disambiguation abort immediately (exit status `2` in standalone CLI; `PatchException` in Morphe) rather than guessing or emitting unverifiable Dalvik bytecode.
- **Runtime input isolation & resilience:** Password, PIN, OTP, number-password, and incognito fields (`IME_FLAG_NO_PERSONALIZED_LEARNING`) bypass Bangla script conversion, Auto-Learn tracking/application, `@mention` and `/command` strip learning/suggestions, typing stats, dictation stats, and local dictation history. Slash-command learning rejects URLs, mid-word slashes, multi-segment paths, `//comment`, and `/.env`; user regex Find/Replace rules enforce pattern/input length limits, paren-depth nested-quantifier rejection, and a 200k-step `BoundedCharSequence` ReDoS guard; Clipboard Drag-to-Reorder executes a ref-counted atomic two-phase non-colliding temporary-timestamp swap with safe rollback below section minimum; Direct-Boot storage guards prevent credential-encrypted fallback leaks before unlock; and `RamblerBackupManager.importJson` enforces a `5 MB` cap while excluding dictation stats and local history.
- **Updater isolation:** `RamblerAutoUpdater` enforces single-flight download locking, clock-rollback-safe auto-checks, HTTPS requests exclusively to `api.github.com/repos/muhib-karim/Rambler-Bangla/` and `github.com/muhib-karim/Rambler-Bangla/releases/download/` (plus GitHub CDN redirects checked per hop), depth/escape-aware JSON parsing, and exact `SHA256SUMS.txt` digest verification before installation.

---

## CI & Verification Suites

| Suite | Scope |
| --- | --- |
| **Python Unit Tests (`tests/python/`)** | `157` stdlib unit tests covering helper logic, AXML UTF-16 safety, lexicon/loanword/`RBLM v2` LM generators, 12-gate benchmark schema & scorer (`test_score_production_benchmark.py`), metadata/version parity, README/Pages integrity (`test_docs_homepage.py`), workflow SHA pinning, and privacy/hygiene guards (`test_release_metadata.py`) |
| **Production Dictation Benchmark (`RamblerProductionBenchmarkV37Test`)** | `953` deterministic cases (`600` curated across `12` categories in `tests/dictation/production_benchmark_v37.jsonl` + `353` locked `tests/dictation/bangla_eval.jsonl` cases) enforcing `12` hard production gates (`scripts/score_production_benchmark.py`) including `0%` false positives, NFC, Bengali well-formedness, idempotency, and latency |
| **Gradle Patch & Extension Suites** | `:patches:verifyGboardCapabilityWiring`, `313` `:patches:test` Dexlib2/contract checks, `:extensions:calculator:testDebugUnitTest`, `:extensions:extension:testDebugUnitTest`, `:extensions:rambler-enhancements:testDebugUnitTest` (unit + Robolectric), and `lintDebug` |
| **Legacy Static Suite (`tests/run_tests.sh`)** | `22` checks building a zero-Google synthetic APK (`fixtures/`), running 51 policy assertions, patching, verifying fail-closed negative exits, v2 signing, astral-label AXML round-trips, and `scripts/verify_apk.sh` |
| **Manual Emulator Smoke (`android-smoke.yml`)** | KVM API 35 emulator install, `RamblerEnhancementsActivity` registration check, ART `cmd package compile -m verify -f` + `VerifyError` logcat gate, and live IME activation check |

---

## Legacy Gboard 18.3.1 Standalone Pipeline

For Gboard `18.3.1.977415014 beta`:

1. `standalone-patcher/dex_patch.py` disassembles `classes*.dex` via `baksmali`, sweeps all unescaped `const-string` values against SHA-256 fingerprints in `fingerprints/gboard-18.3.1.json`, verifies cleanup-builder and prompt-owner anchors, and traces `{ENABLED_LANGUAGES}` dataflow.
2. Hooks call `extension-src/.../GboardRamblerLiteScriptRuntime` (`selectHinglishOverrideRule`, `rewriteCleanupPromptScriptGate`), leaving stock strings intact as fail-safe inputs.
3. Only modified DEX files are reassembled with `smali`; the extension DEX is appended as the next `classesN.dex`, leaving output unsigned until the builder signs it. `rename/` handles package-identity rewrites for side-by-side installs.
