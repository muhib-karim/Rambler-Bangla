# Handoff — Rambler Bangla

**Date:** 2026-12-02  
**Repo:** `muhib-karim/Rambler-Bangla` (`origin/main`, tag `v32.12.0`, PR #74 `3b33dc8`)

## Current Status
- **Latest release:** [`v32.12.0`](https://github.com/muhib-karim/Rambler-Bangla/releases/tag/v32.12.0) (`60` Morphe patches targeting Gboard `18.5.4.993608717-release-arm64-v8a`, persistent maintainer signing key `679cfdec...`, `published_at = 2026-12-02T09:59:58Z`).
- **Release assets (all HTTP 200 verified):**
  - `patches-32.12.0.mpp` (`8,294,225` B, sha256 `18305415831c7e962d79df24c7a1ec5f3cf04234f9df87ac972d817a1dba29c8`)
  - `RamblerBangla-v32.12.0-gboard-18.5.4-arm64-v8a.apk` (`89,486,443` B, sha256 `efad16f009d5cac7d4362c4b8fa4abe7f5e87d1531328e978cd945e9ecee774a`)
  - `SHA256SUMS.txt` (`203` B, resolves both digests cleanly for `RamblerAutoUpdater`)
- **What `v32.12.0` delivered:**
  - **CI & metadata hardening:** Wired `:extensions:calculator:testDebugUnitTest` and `dev.jason.gboardpatches.extension.swiftkey.*` into `.github/workflows/ci.yml`; expanded `tests/python/test_release_metadata.py` with active SVG/doc claim checks, cross-file version parity, and SHA-pinned workflow/`permissions` enforcement; zero `ResourceWarning`s across all `141` Python unit tests under `-W default`.
  - **Code & bundle polish:** Updated `patches/build.gradle.kts` (`Unified 60-patch Morphe suite`) and `RamblerBanglaPhonetic` / `patches-list.json` (`144,558`-word lexicon, `20,609` CMU-audited loanwords, `25,000` Banglish words); removed decompiler comments and fixed raw-collection types across `GboardRamblerScriptFix`, `GboardRamblerEnglishWords`, `GboardRamblerSegmentLock`, `GboardRamblerTier1`, `GboardRamblerBanglaLexicon`, and `GboardKeyboardAppearanceSettingsGroupFeature`.
  - **Documentation & visuals parity:** Updated `README.md`, `docs/index.html`, `docs/banner.svg`, `docs/feature-showcase.svg`, `CHANGELOG.md`, `ATTRIBUTION.md`, `THIRD-PARTY-NOTICES.md`, `NOTICE`, `docs/LICENSING-AUDIT.md`, `docs/ARCHITECTURE.md`, `docs/README.md`, `docs/RELEASING.md`, `docs/USER_GUIDE.md`, `docs/VALIDATION.md`, `AGENTS.md`, `CONTRIBUTING.md`, and `.github/PULL_REQUEST_TEMPLATE.md`.

## Verified Decisions & Constraints
- **Gboard `18.5.4` remains the only verified target:** Do not move to `18.8.0-beta` (`Lwim → Lauco` silent `VerifyError`) without explicit validation; `18.6.x` is the safer intermediate step if upgrading later.
- **Persistent maintainer signing (`679cfdec...`):** Signed APKs are built from a draft release via `.github/workflows/private-test-build.yml`, preserving in-place upgrades and user data.
- **Biasing dictionary ceilings unchanged:** `500` total words and `100` contact names; Bengali lexicon stays deterministically built by `scripts/build_bangla_lexicon.py` (`144,558` words).
- **No binaries in git & zero active Colab sessions:** Build/patch outputs stay out of git; Colab sessions terminated cleanly (`No active sessions found`) after downloading verified build artifacts.
- **Git history caveat:** `HEAD` (`main`) and release binaries have zero occurrences of personal emails or local secret/workspace paths; older pre-`v32.11.0` commits remain in git history unless an explicit history rewrite (`git filter-repo`) is requested.

## Test Results (`v32.12.0`)
- **Local Python, selftests & scans:** `141/141` Python unit tests OK (`0` `ResourceWarning`s), `ci_gate_selftest.sh` PASS, `url_allowlist_selftest.sh` PASS, and `0` forbidden hits across `1,280` tracked files.
- **GitHub Actions (PR #74 `a873187` → `3b33dc8`):** `Morphe patches & Android extensions`, `Static suite`, `tests`, and `Python unit tests (patcher helpers)` all `success`; `private-test-build.yml` run `46855581167` `success`.
- **Colab Gradle, Morphe CLI & Local DEX Verification (`rambler-v32120`):** Full Gradle verification (`:extensions:calculator:testDebugUnitTest`, `:extensions:rambler-enhancements:testDebugUnitTest`, `lintDebug`, `:patches:verifyGboardCapabilityWiring`, `:patches:test`, `:patches:buildAndroid`, `generatePatchesList`, `:extensions:extension:testDebugUnitTest` for `advancedvoice.*`, `rambler.*`, `swiftkey.*`) passed; stock Gboard `18.5.4` patched cleanly with `patches-32.12.0.mpp` (`26,862` unique class defs across `7` DEX files, `0` duplicates, `0` privacy hits in `.mpp` or DEX).
- **Not yet verified on physical hardware:** Live mic Bangla dictation accuracy, real-device battery and screen-rotation behavior during Rambler dictation, dictation haptics vibration feel, Auto-Learn surrounding-text reflection (`Lpcn;->l`/`Lpdx`), `10 s` poll overhead, and whether dictionary seeding reaches Gboard's `UserFeatureCache`.

## Exact Next Steps
1. Verify on a physical device: live mic Bangla dictation accuracy, Rambler battery & screen-rotation continuity, opt-in dictation haptics feel, Auto-Learn surrounding-text reflection, `10 s` poll IME-thread cost, and `UserFeatureCache` seeding.
2. Decide whether to leave pre-`v32.11.0` git commits intact or explicitly authorize a force-pushed `git filter-repo` history rewrite.
3. Decide the next major track (`18.6.x`/`18.8.0-beta` Gboard bump, `v33.0.0` Offline Voice with `sherpa-onnx`, or extensions-side personalized neural ASR rescoring).
