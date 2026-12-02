# Handoff — Rambler Bangla

**Date:** 2026-12-02  
**Repo:** `muhib-karim/Rambler-Bangla` (`origin/main`, tag `v32.11.0`, PR #70 `90cbcc5`)

## Current Status
- **Latest release:** [`v32.11.0`](https://github.com/muhib-karim/Rambler-Bangla/releases/tag/v32.11.0) (60 Morphe patches targeting Gboard `18.5.4.993608717-release-arm64-v8a`, persistent maintainer signing key `679cfdec...`, `published_at = 2026-12-02T08:00:19Z`).
- **Release assets (all HTTP 200 verified):**
  - `patches-32.11.0.mpp` (`8,292,279` B, sha256 `18bb2f314928128baa3c6580e357f06ac71688d3bbcffed9ecada17305f2bd01`)
  - `RamblerBangla-v32.11.0-gboard-18.5.4-arm64-v8a.apk` (`89,486,443` B, sha256 `f96bffff1edca5e785e0564bf1f50edb1720c4f1d21ce267fc87ca39e213b78e`)
  - `SHA256SUMS.txt` (`203` B, resolves both digests cleanly for `RamblerAutoUpdater`)
- **What `v32.11.0` delivered:**
  - **Upstream Gboard `18.5.4` Rambler stability & battery fixes (`jasonwu1994/Gboard-patches` v4.6.0):** Added process-latched `isRamblerSelectedForProcess()` in `GboardRamblerOfficialSelectionRuntime` + `GboardAdvancedVoiceRuntime` + `GboardAdvancedVoiceStockPolicy` (skips Smart Dictation speech-recognizer polling when Rambler is active, stays `false` in voice settings, adds `cache_and_coalesce_sbg_availability_checks`, while keeping `enable_agentic_dictation` forced ON so Rambler+ works without restart) and enforced `MIN_DEACTIVATION_DELAY_MS = 250L` for `agentic_dictation_deactivation_delay_ms` in `GboardRamblerStockPolicy` to survive screen rotation.
  - **Opt-in Dictation Haptics (`abotmaker` v1.3.8):** Added `RamblerDictationHaptics` + `RamblerDictationStats` + `RamblerEnhancementsSettings` + `RamblerEnhancementsActivity` toggle (`DEFAULT_DICTATION_HAPTICS_ENABLED = false`), playing crisp start click / soft stop tick with `VibrationAttributes.USAGE_ALARM` fallback on API 33+ when touch feedback is disabled.
  - **Complete Backup/Restore & Shift-Recase Cache:** `RamblerBackupManager` now exports/restores `dictationHapticsEnabled`, `autoLearnFixesEnabled`, and `autoLearnToastEnabled`; `RamblerSwiftKeyStripRecase` and `RamblerAtMentionStripRuntime` cache per-class `Field[]` reflection, check `findCandidateList` before probe allocation, and blacklist controllers without `List` fields (`NO_LIST_CONTROLLERS`).
  - **Privacy, Path Hygiene & CI Guards:** Scrubbed personal email handles from source/tests and hardcoded local paths from `scripts/build_bangla_lexicon.py` and `HANDOFF.md`; added `tests/python/test_release_metadata.py` (6 metadata/privacy/path tests), added `:extensions:extension:testDebugUnitTest` voice/Rambler suites to `.github/workflows/ci.yml`, and set `org.gradle.jvmargs = -Xmx3g -XX:MaxMetaspaceSize=768m` in `gradle.properties`.

## Verified Decisions & Constraints
- **Gboard `18.5.4` remains the only verified target:** Do not move to `18.8.0-beta` (`Lwim → Lauco` silent `VerifyError`) without explicit validation; `18.6.x` is the safer intermediate step if upgrading later.
- **Persistent maintainer signing (`679cfdec...`):** Signed APKs are built from a draft release via `.github/workflows/private-test-build.yml`, preserving in-place upgrades and user data.
- **Biasing dictionary ceilings unchanged:** `500` total words and `100` contact names; Bengali lexicon stays generated deterministically by `scripts/build_bangla_lexicon.py` (`144,558` words).
- **No binaries in git & zero active Colab sessions:** Build/patch outputs stay out of git; Colab sessions terminated cleanly (`No active sessions`) after downloading verified build artifacts.
- **Git history caveat:** `HEAD` (`main`) and `v32.11.0` binaries have zero occurrences of personal emails; older pre-`v32.11.0` git commits still exist in git history unless an explicit history rewrite (`git filter-repo`) is requested.

## Test Results (`v32.11.0`)
- **Local Python & CI selftests:** `138/138` Python unit tests OK (`test_release_metadata.py` included), `ci_gate_selftest.sh` PASS, `url_allowlist_selftest.sh` PASS.
- **GitHub Actions (PR #70 `7ff5374` → `90cbcc5`):** `Morphe patches & Android extensions` (including `:extensions:extension:testDebugUnitTest`, `:extensions:rambler-enhancements:testDebugUnitTest`, `lintDebug`, `:patches:test`), `Static suite`, `tests`, and `Python unit tests` all `success`; `private-test-build.yml` run `46837155730` `success`.
- **Colab Morphe CLI & Local DEX Verification:** `60/60` patches applied cleanly to stock Gboard `18.5.4`; `classes.dex`..`classes7.dex` contain `26,862` unique class defs with `0` duplicates, all expected `v32.11.0` classes/strings present, and `0` personal-email hits in `patches-32.11.0.mpp` (`742` entries) or any APK DEX file.
- **Not yet verified on physical hardware:** Live battery and screen-rotation behavior during Rambler dictation, dictation haptics vibration feel, live mic Bangla dictation accuracy, Auto-Learn surrounding-text reflection (`Lpcn;->l`/`Lpdx`) on real `18.5.4`, `10 s` poll overhead on IME thread, and whether dictionary seeding reaches Gboard's `UserFeatureCache`.

## Exact Next Steps
1. Verify on a physical device: live Rambler battery & screen-rotation continuity, opt-in dictation haptics feel, live mic Bangla dictation accuracy, Auto-Learn surrounding-text reflection, `10 s` poll IME-thread cost, and `UserFeatureCache` seeding.
2. Decide whether to leave pre-`v32.11.0` git commits intact or explicitly authorize a force-pushed `git filter-repo` history rewrite.
3. Decide the next major track (`18.6.x`/`18.8.0-beta` Gboard bump, `v33.0.0` Offline Voice with `sherpa-onnx`, or extensions-side personalized neural ASR rescoring).
