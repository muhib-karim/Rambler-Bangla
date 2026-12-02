# Handoff — Rambler Bangla

**Date:** 2026-12-02  
**Repo:** `muhib-karim/Rambler-Bangla` (`origin/main`, tag `v32.11.1`, PR #72 `df712e8`)

## Current Status
- **Latest release:** [`v32.11.1`](https://github.com/muhib-karim/Rambler-Bangla/releases/tag/v32.11.1) (60 Morphe patches targeting Gboard `18.5.4.993608717-release-arm64-v8a`, persistent maintainer signing key `679cfdec...`, `published_at = 2026-12-02T09:03:58Z`).
- **Release assets (all HTTP 200 verified):**
  - `patches-32.11.1.mpp` (`8,294,076` B, sha256 `d5ae1fc6d23cee7a7572fab20b86a1357e5c0a5b4f3c0b255cbf3e80bd2dc1ed`)
  - `RamblerBangla-v32.11.1-gboard-18.5.4-arm64-v8a.apk` (`89,486,443` B, sha256 `580bc75e8d79bea5dcf1bd10381b9e6df080140c0d52f4ee06b1891e8a3a2635`)
  - `SHA256SUMS.txt` (`203` B, resolves both digests cleanly for `RamblerAutoUpdater`)
- **What `v32.11.1` delivered (on top of `v32.11.0`):**
  - **Velar nasal transliteration (`GboardRamblerScriptFix.transliterate`):** Emits `ঙ্গ` (`\u0999\u09cd\u0997`) instead of `নগ` for intervocalic `ng + vowel`, preserving plural suffixes (`-গুলো` / `-গুলা`).
  - **Systemic OOV lexicon recovery (`GboardRamblerBanglaLexicon`):** Repairs unmerged nasal conjuncts (`নগ/ন্গ/ংগ → ঙ্গ`, `নক/ন্ক/ংক → ঙ্ক`, etc.), medial independent vowels after consonants (`আ → া`, `অ → ""`, plus unique single-consonant resolution on words `>= 5` chars scoped after `hasValidStemAndSuffix` so valid words like `দইটা` stay intact), Romanized `া` stripping / dropped intervocalic consonant recovery (`>= 7` chars excluding loanword clusters), and generalized OOV noun classifier `-তা* → -টা*` repair (`লেখাতা → লেখাটা`, guarding abstract `-তা` nouns and 2nd-person `-তা` verbs like `বলতা`/`আসতা`).
  - **Normalizer phrase, loanword & context fixes (`GboardRamblerBanglaNormalizer`):** Adds `একুরেত`/`একুরেট`/`একিউরেট` → `অ্যাকিউরেট`, `লেখাতা → লেখাটা` in `SPELLING_FIXES`, compound adverb enclitics (`সুন্দর ভাবেই → সুন্দরভাবেই`, etc.), and clause-final / verb-preceded `জনি না → জানি না` while keeping name subjects intact.
  - **Carried from `v32.11.0`:** Upstream `Gboard-patches v4.6.0` Rambler battery & `250 ms` screen-rotation fixes + SBG coalescing, opt-in Dictation Haptics (`abotmaker v1.3.8`), complete JSON Backup/Restore, zero-allocation Shift-recase cache, privacy scrub, and CI metadata/privacy/Gradle heap guards.

## Verified Decisions & Constraints
- **Gboard `18.5.4` remains the only verified target:** Do not move to `18.8.0-beta` (`Lwim → Lauco` silent `VerifyError`) without explicit validation; `18.6.x` is the safer intermediate step if upgrading later.
- **Persistent maintainer signing (`679cfdec...`):** Signed APKs are built from a draft release via `.github/workflows/private-test-build.yml`, preserving in-place upgrades and user data.
- **Biasing dictionary ceilings unchanged:** `500` total words and `100` contact names; Bengali lexicon stays generated deterministically by `scripts/build_bangla_lexicon.py` (`144,558` words).
- **No binaries in git & zero active Colab sessions:** Build/patch outputs stay out of git; Colab sessions terminated cleanly (`No active sessions`) after downloading verified build artifacts.
- **Git history caveat:** `HEAD` (`main`) and `v32.11.x` binaries have zero occurrences of personal emails; older pre-`v32.11.0` git commits still exist in git history unless an explicit history rewrite (`git filter-repo`) is requested.

## Test Results (`v32.11.1`)
- **Local Python & CI selftests:** `138/138` Python unit tests OK, `ci_gate_selftest.sh` PASS, `url_allowlist_selftest.sh` PASS.
- **GitHub Actions (PR #72 `1ddbb48` → `df712e8`):** `Morphe patches & Android extensions` (including `:extensions:extension:testDebugUnitTest`, `:extensions:rambler-enhancements:testDebugUnitTest`, `lintDebug`, `:patches:test`), `Static suite`, `tests`, and `Python unit tests` all `success`; `private-test-build.yml` run `46847009871` `success`.
- **Colab Morphe CLI & Local DEX Verification:** `60/60` patches applied cleanly to stock Gboard `18.5.4`; `classes.dex`..`classes7.dex` contain `26,862` unique class defs with `0` duplicates, `repairMedialIndependentVowelInValid`/`repairRomanizedAakarInValid`/`fixClauseFinalJoniNa`/`32.11.1` present, and `0` personal-email hits in `patches-32.11.1.mpp` or any APK DEX file.
- **Not yet verified on physical hardware:** Live mic Bangla dictation accuracy with `v32.11.1` rules, real-device battery and screen-rotation behavior during Rambler dictation, dictation haptics vibration feel, Auto-Learn surrounding-text reflection (`Lpcn;->l`/`Lpdx`), `10 s` poll overhead, and whether dictionary seeding reaches Gboard's `UserFeatureCache`.

## Exact Next Steps
1. Verify on a physical device: live mic Bangla dictation accuracy, Rambler battery & screen-rotation continuity, opt-in dictation haptics feel, Auto-Learn surrounding-text reflection, `10 s` poll IME-thread cost, and `UserFeatureCache` seeding.
2. Decide whether to leave pre-`v32.11.0` git commits intact or explicitly authorize a force-pushed `git filter-repo` history rewrite.
3. Decide the next major track (`18.6.x`/`18.8.0-beta` Gboard bump, `v33.0.0` Offline Voice with `sherpa-onnx`, or extensions-side personalized neural ASR rescoring).
