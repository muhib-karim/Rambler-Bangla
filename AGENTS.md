# AGENTS.md — project rules for coding agents

## Project
- What it is: Rambler Bangla, a source-only, fail-closed patch layer keeping Gboard voice typing in Bengali script — shipping primarily as a **60-patch Morphe 2.1 Gradle suite for Gboard 18.5.4** (`patches/`, `extensions/`), alongside the **legacy Gboard 18.3.1 standalone Python smali patcher** (`standalone-patcher/`, `extension-src/`).
- Stack: Kotlin/Dexlib2 Morphe patches & Java Android `.rve` extensions (`patches/`, `extensions/`), Python 3 smali patcher (`standalone-patcher/dex_patch.py`, stdlib only), pure-Java policy runtime (`extension-src/`), bash static suite on a synthetic APK fixture (`fixtures/`, `tests/run_tests.sh`), and GitHub Pages site (`docs/index.html`).

## Commands
- Fast Python tests (stdlib only, 141 tests): `python3 -W default -m unittest discover -s tests/python -v`.
- CI selftests: `bash .github/scripts/ci_gate_selftest.sh && bash .github/scripts/url_allowlist_selftest.sh`.
- Morphe & Android extensions (needs JDK 21, Android SDK 35/36, GitHub Packages credentials): `./gradlew --no-daemon :extensions:extension:syncExtension :extensions:calculator:testDebugUnitTest :extensions:calculator:syncExtension :extensions:rambler-enhancements:testDebugUnitTest :extensions:rambler-enhancements:lintDebug :extensions:rambler-enhancements:syncExtension :patches:verifyGboardCapabilityWiring :patches:test :patches:buildAndroid generatePatchesList` and `:extensions:extension:testDebugUnitTest` (`advancedvoice.*`, `rambler.*`, `swiftkey.*`).
- Legacy 18.3.1 static suite: needs the pinned toolchain (`scripts/bootstrap_tools.sh`); run in CI (`.github/workflows/ci.yml`), not on a shared or memory-tight machine.

## Rules
- Read `docs/PROJECT_BRAIN.md` before changing anything; keep its Status and Next step current.
- Fail-closed is the product: a fingerprint, anchor or dataflow miss must abort, never guess.
- Never commit APKs, dex files, keystores, signing keys, personal email handles, Google content, or phone diagnostics. Fingerprints stay hash-only.
- Keep `README.md` Python unit test count and `docs/banner.svg` / `docs/feature-showcase.svg` version numbers synced with `gradle.properties`.
- Small logical commits, CI green before merge, never force-push, never push to `main`.

## Memory
- `docs/PROJECT_BRAIN.md` is this repo's persistent memory. Update Status / Next step after each meaningful step and append a
  Session log line before you stop. Commit it with your work.
