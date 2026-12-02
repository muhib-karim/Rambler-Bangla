# Handoff — Rambler Bangla

**Date:** 2026-12-02  
**Repo:** `/root/workspace/rambler-work/Rambler-Bangla` (`origin/main`, tag `v32.10.0`, PR #68 `c547217`)

## Current Status
- **Latest release:** [`v32.10.0`](https://github.com/muhib-karim/Rambler-Bangla/releases/tag/v32.10.0) (60 Morphe patches targeting Gboard `18.5.4.993608717-release-arm64-v8a`, persistent maintainer signing key `679cfdec...`).
- **Release assets (all HTTP 200 verified):**
  - `patches-32.10.0.mpp` (`8,290,299` B, sha256 `a13cdde48233aba2c6fa073599ecef7e98ea9cafb9aaf24bd21520b32dfd5504`)
  - `RamblerBangla-v32.10.0-gboard-18.5.4-arm64-v8a.apk` (`89,470,059` B, sha256 `aa7fdce4d4719a230b64fb155a10087cc44ac34d04c182020aa6f6c16ae10205`)
  - `SHA256SUMS.txt` (resolved both digests cleanly for `RamblerAutoUpdater`)
- **What `v32.10.0` delivered:**
  - **Bangla dictation spelling overhaul:** Fixed `skeleton2` `্জ` conjunct collision via jofola pre-pass (`জড়ে → জোরে`, keeping `জর্জ`/`চার্জ`/`চেঞ্জ`/`ইঞ্জিন`/`লজ্জা`), added colloquial `-সি/-সে/-সো` verb repair and genitive `-েরতা → -েরটা`, restricted trailing-`-ো` stripping to `্রো` conjuncts, protected valid agglutinative suffixes before L2/L3/L4, and added `80 ms` active-voice wait in `GboardRamblerBanglaLexicon`; added word-bounded phrase matching + context-guarded repairs in `GboardRamblerBanglaNormalizer`; expanded Banglish exceptions, CMUdict loan rules, and Bangla Academy prompt instructions.
  - **Auto-Learn From My Fixes binding & lifecycle:** Bound Gboard `18.5.4` `Lpcn;->l(III)Lpdx;` and `Lpdx` getters (`l`, `n`, `m`) via `RamblerDynamicConfig`, wired `onVoiceStart` and `onKeyboardHidden` lifecycle hooks, and set `1,500 ms` initial delay (opt-in, default off, `MAX_WORDS = 500`, `5/session`).
  - **Contact-cap wording sync:** Updated UI/patch metadata (`patches-list.json`, `RamblerEnhancementsPatches.kt`, `RamblerEnhancementsActivity.java`, `README.md`) to reflect the `100` contact-name cap.

## Verified Decisions & Constraints
- **Gboard `18.5.4` remains the only verified target:** Do not move to `18.8.0-beta` (`Lwim → Lauco` silent `VerifyError`) without explicit validation; `18.6.x` is the safer intermediate step if upgrading later.
- **Persistent maintainer signing (`679cfdec...`):** Signed APKs are built from a draft release via `.github/workflows/private-test-build.yml`, preserving in-place upgrades and user data.
- **Biasing dictionary ceilings unchanged:** `500` total words and `100` contact names; Bengali lexicon stays generated deterministically by `scripts/build_bangla_lexicon.py` (`144,558` words).
- **No binaries in git & zero active Colab sessions:** Build/patch outputs stay out of git; Colab sessions terminated cleanly after downloading verified build artifacts.

## Test Results (`v32.10.0`)
- **Local Python & CI selftests:** `132/132` Python unit tests OK, `ci_gate_selftest.sh` PASS, `url_allowlist_selftest.sh` PASS.
- **GitHub Actions (PR #68 `695ca99` → `c547217`):** `Morphe patches & Android extensions`, `Static suite`, `tests`, and `Python unit tests` all `success`; `private-test-build.yml` run `46822478530` `success`.
- **Colab Morphe CLI & JADX/DEX:** `60/60` patches applied cleanly to stock Gboard `18.5.4`; `fhv.java`, `RamblerDynamicConfig`, `GboardRamblerBanglaLexicon` (`--show-bad-code`), `GboardRamblerBanglaNormalizer`, and `RamblerLearnedFixesTracker` inspected.
- **Not yet verified on physical hardware:** Live mic Bangla dictation accuracy, Auto-Learn surrounding-text reflection on real `18.5.4`, `10 s` poll overhead on IME thread, and whether dictionary seeding reaches Gboard's `UserFeatureCache`.

## Exact Next Steps
1. Verify on a physical device: live mic Bangla dictation accuracy, Auto-Learn surrounding-text reflection, `10 s` poll IME-thread cost, and `UserFeatureCache` seeding (`verification_protocol_b`).
2. Decide the next major track (`18.6.x`/`18.8.0-beta` Gboard bump, `v33.0.0` Offline Voice with `sherpa-onnx`, or extensions-side personalized neural ASR rescoring).
