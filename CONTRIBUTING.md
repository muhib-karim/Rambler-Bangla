# Contributing

Thanks for helping. A few ground rules keep this project safe to use. Please
also read the [Code of Conduct](CODE_OF_CONDUCT.md).

## Where to start

- [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) explains the patcher
  pipeline, the policy runtime and the CI suite.
- [`docs/USER_GUIDE.md`](docs/USER_GUIDE.md) shows how the tools are run
  end to end.
- Bugs and ideas go in [issues](https://github.com/muhib-karim/Rambler-Bangla/issues/new/choose).
  Security problems go to the private form described in
  [`SECURITY.md`](SECURITY.md).

## Before you open a pull request

1. Run the fast Python unit & CI guard tests (standard library only, expect `0` warnings):

   ```bash
   python3 -W default -m unittest discover -s tests/python -v
   bash .github/scripts/ci_gate_selftest.sh && bash .github/scripts/url_allowlist_selftest.sh
   ```

2. Run the Morphe & Android extension Gradle suite (when modifying `patches/` or `extensions/`; requires JDK 21, Android SDK 35/36, and `GITHUB_ACTOR` + `GITHUB_TOKEN` with `packages:read`):

   ```bash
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
   ./gradlew --no-daemon :extensions:extension:testDebugUnitTest \
     --tests "dev.jason.gboardpatches.extension.advancedvoice.*" \
     --tests "dev.jason.gboardpatches.extension.rambler.*" \
     --tests "dev.jason.gboardpatches.extension.swiftkey.*"
   ```

3. For legacy 18.3.1 standalone-patcher changes, fetch the pinned toolchain and run the static suite:

   ```bash
   bash scripts/bootstrap_tools.sh
   pip install androguard==4.1.4
   source tools/tool-env.sh
   bash tests/run_tests.sh      # expect "TEST SUITE: 22 passed, 0 failed"
   ```

   CI runs all three suites on every push and pull request.
4. Keep changes small and targeted. Both patchers are fail-closed on purpose:
   a fingerprint or bytecode-anchor mismatch must abort, never guess.
5. Conversion or lexicon changes need regression fixtures/tests; update `README.md` test counts whenever Python tests are added or removed (`test_docs_homepage.py` enforces exact parity).
6. If you change `data/loanspell/overrides.tsv`, regenerate the Java with
   `data/loanspell/gen_java.py`; a unit test checks the two stay in sync.
7. Update the docs and [`CHANGELOG.md`](CHANGELOG.md) when behaviour changes.
   The pull request template has a short checklist.

## What not to commit

- APKs, dex files, keystores or signing keys (`.gitignore` blocks the common
  ones).
- Google or third-party app content. The test fixture is synthetic for
  this reason. Fingerprints are stored as SHA-256 hashes, never as the full
  strings.
- API keys, tokens, or personal data, including diagnostic logs from a phone.

## Licence

By contributing you agree your work is released under GPL-3.0, the
project licence (see `LICENSE`).
