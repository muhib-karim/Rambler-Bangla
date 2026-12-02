# Project brain

Working memory for coding agents, required by [`AGENTS.md`](../AGENTS.md). Keep
**Status** and **Next step** current, and append one **Session log** line before
you stop. Rules live in `AGENTS.md`; history lives in git and
[`CHANGELOG.md`](../CHANGELOG.md). Do not copy either here.

## Status

- **Latest release ([`v32.12.0`](https://github.com/muhib-karim/Rambler-Bangla/releases/tag/v32.12.0)):**
  Merged via [PR #74](https://github.com/muhib-karim/Rambler-Bangla/pull/74) (`3b33dc8`), targeting
  Gboard `18.5.4.993608717-release-arm64-v8a` with **60 selectable Morphe patches**.
  - Published assets (all HTTP 200 verified, `published_at = 2026-12-02T09:59:58Z`):
    `patches-32.12.0.mpp` (`8,294,225` B, sha256 `18305415…`),
    maintainer-signed `RamblerBangla-v32.12.0-gboard-18.5.4-arm64-v8a.apk` (`679cfdec…`,
    `89,486,443` B, sha256 `efad16f0…`, `private-test-build.yml` run `46855581167`),
    and `SHA256SUMS.txt` (`203` B).
- **CI, code & documentation hardening (`v32.12.0`, carrying `v32.11.0`–`v32.11.1`):**
  - **CI & metadata guards:** `.github/workflows/ci.yml` now runs `:extensions:calculator:testDebugUnitTest`
    and `dev.jason.gboardpatches.extension.swiftkey.*` in addition to `advancedvoice.*`,
    `rambler.*`, `rambler-enhancements` tests/lint, and `:patches:test`. `test_release_metadata.py`
    enforces UTC `created_at`, `60`-patch `patches-list.json`, zero-hit privacy/workspace-path checks,
    SVG/doc active-claim & version parity, and SHA-pinned workflows with `permissions`.
  - **Code & bundle metadata:** Updated `patches/build.gradle.kts` (`Unified 60-patch Morphe suite`),
    `RamblerBanglaPhonetic` / `patches-list.json` (`144,558`-word lexicon, `20,609` loanwords, `25,000`
    Banglish words), and cleaned decompiler comments / raw-collection types across
    `GboardRamblerScriptFix`, `GboardRamblerEnglishWords`, `GboardRamblerSegmentLock`,
    `GboardRamblerTier1`, `GboardRamblerBanglaLexicon`, and `GboardKeyboardAppearanceSettingsGroupFeature`.
  - **Docs & SVGs:** Synced `README.md`, `docs/index.html`, `docs/banner.svg`, `docs/feature-showcase.svg`,
    `CHANGELOG.md`, `ATTRIBUTION.md`, `THIRD-PARTY-NOTICES.md`, `NOTICE`, `docs/LICENSING-AUDIT.md`,
    `docs/ARCHITECTURE.md`, `docs/README.md`, `docs/RELEASING.md`, `docs/USER_GUIDE.md`,
    `docs/VALIDATION.md`, `AGENTS.md`, `CONTRIBUTING.md`, and `.github/PULL_REQUEST_TEMPLATE.md`.
- **Verification status:**
  - **Verified (local, CI, Colab Morphe CLI, DEX):** `141` Python unit tests (`0` `ResourceWarning`s) +
    CI gate / URL allowlist selftests + `0` forbidden hits across `1,280` tracked files; all `4`
    GitHub Actions CI checks passed on PR #74 (`a873187`); Colab Gradle test/lint/build suite
    built `patches-32.12.0.mpp` (`60` patches) and patched stock Gboard `18.5.4` cleanly (`26,862`
    unique class defs across `7` DEX files, `0` duplicates, `0` privacy hits in `.mpp` and DEX).
  - **Unverified on physical device:** live microphone Bangla dictation accuracy, hardware battery
    and screen-rotation continuity during Rambler dictation, opt-in dictation haptics vibration feel,
    Auto-Learn surrounding-text reflection (`Lpcn;->l`/`Lpdx`), `10 s` poll overhead, and whether
    dictionary seeding reaches Gboard's `UserFeatureCache`.
- `README.md` quotes the number of Python unit tests, and `tests/python/test_docs_homepage.py`
  fails if it is wrong. Update the number whenever a test is added or removed.

## Next step

1. Verify on physical device: live mic Bangla dictation accuracy, Rambler battery & screen-rotation
   continuity, dictation haptics feel, Auto-Learn surrounding-text reflection (`Lpcn;->l` / `Lpdx`),
   `10 s` poll overhead, and whether dictionary seeding reaches Gboard's `UserFeatureCache`.
2. Decide if historical pre-`v32.11.0` git commits need a `git filter-repo` history rewrite (`HEAD`
   and binary assets are clean).
3. Choose next milestone: Gboard `18.6.x` / `18.8.0-beta` (`Lwim → Lauco`) migration, `v33.0.0`
   Offline Voice (`sherpa-onnx` + Silero VAD + on-demand Parakeet TDT / IndicConformer models), or
   extensions-side personalized neural ASR rescoring.
4. Keep upstream syncs (`jasonwu1994/Gboard-patches`, `abotmaker/gboard-rambler-enhancements`,
   `johninnld/nl-morphe-patches`) attributed in `ATTRIBUTION.md` and `THIRD-PARTY-NOTICES.md`.

## Session log

- 2026-11-28 (v32.5.0): Reworked **SwiftKey Mode** (`Patches → Keyboard → SwiftKey Mode`) so every toggle is OFF by default (stock Gboard on fresh install); Shift now cycles word case on Gboard's native suggestion strip via `RamblerSwiftKeyStripCase` (tap to apply, double-tap Caps Lock untouched), replacing v32.4.0 in-place cycling and its trigger setting; removed the 1-tap SwiftKey Preset (it only flipped native Gboard settings) and all Gboard-setting mirroring; added on-device `GboardSwiftKeyTypingStats` (password/PIN/incognito fail-closed) and clipboard shortcuts.
- 2026-11-28 (v32.4.0): Added **SwiftKey Mode** (`Patches → Keyboard → SwiftKey Mode`: in-place Shift-to-Capitalize word at cursor defaulting to Double-tap with Single-tap selectable, smart space trim before punctuation, custom text-expansion shortcuts on Gboard's native strip via `RamblerSwiftKeyShortcutsStore`, and reversible 1-tap SwiftKey Preset with 200 ms long-press); upgraded `RamblerAtMentionStore` + `RamblerAtMentionStripRuntime` for full-email & 1-digit prefix suggestions (`1` → `11name@gmail.com`) with strict OTP/PIN/number/unit guards; phonetically audited all Aksharantar loanwords against CMUdict (`20,609` clean entries, fixing `these→দিজ`, `those→দোজ`, `will→উইল`, `who→হু`, `whose→হুজ`); added generalized trailing-`ো`, full-lexicon single-homophone & missing-hasanta repairs (`পৌষ মাস`, `ফাল্গুন মাস`, `চৈত্র মাস`, `আগের চেয়ে`, `কিবোর্ডে`); and refreshed README/Pages/SVGs/credits.
- 2026-11-28 (v32.3.0): Added hasanta-tolerant & nasal+sibilant (`নস/নশ→ংস`) conjunct repair to `GboardRamblerBanglaLexicon.skeleton3`, added `টুকু`/`তুকু→টুকু` suffix + `-তেশি/-তেশে/-তেশো → -তেছি/-তেছে/-তেছো` verb endings, expanded `JOIN_PAIRS` (`chchh`, `nt`, `nsh`, etc.), added contextual `এখান → এখন` (preserving `এখান থেকে`/`পর্যন্ত`) + `মনে হচ্ছে`/`পুরোপুরি`/`বাংলাটা` fixes, wired the 25k Banglish table into `GboardRamblerSentenceLang.classify()` for Mixed (`abc → বাংলা`), and added the 20–30s Android install timing note to `RamblerEnhancementsActivity` App updates UI.
- 2026-11-28 (v32.2.0): Eliminated `GboardRamblerLoanSpell` first-dictation cold-miss (`client → কলিএনত`, `everything → এভেরয়থিং`) via preload in `RamblerTextPipeline.syncActiveGboardKeyboard` + 150ms `READY.await`, added 9 systematic CMUdict repairs + 60+ curated Bangladeshi loanwords (`ক্লায়েন্ট`, `এভরিথিং`, `অ্যান্ড্রয়েড`, `ফ্লুয়েন্সি`, `মাল্টিলিঙ্গুয়াল`, `আপডেটেড`, `ডাউনলোডেড`), enabled Bengali conversion inside English-heavy Mixed (`abc → বাংলা`) clauses in `GboardRamblerSentenceLang`, added lexicon-backed hyphenated case-suffix joining (`কাল-কে → কালকে`, preserving `বাংলা-ইংলিশ`), and added `PackageManager.INSTALL_SCENARIO_FAST` + 256KB staging buffer in `RamblerAutoUpdater` for faster Android 12–16 updates.
- 2026-11-28 (v32.1.0): Added language-wide Level-3 dental↔retroflex (`ট/ঠ/ত/থ`, `ড/ঢ/দ/ধ`), initial `আ↔অ`, `ৈ→ই`, colloquial verb (`-তেসি/-তেসে → -তেছি/-তেছে`), and Level-4 vowel-tolerant matching to `GboardRamblerBanglaLexicon`, fixed illegal `্য় → ্য` jofola in `GboardRamblerScriptFix.transliterate()` and `GboardRamblerBanglaNormalizer`, strengthened `GEMINI_PURE_BANGLA_INSTRUCTION` for fast colloquial speech, and verified all real-phone dictation samples (`ফাটাফাটি`, `ব্যাপার`, `সবই`, `ঠিকমতো`, `একদম`, `অবস্থা`, `লিখতেছি`, `বেশিরভাগ`, `ক্লিয়ারলি`).
- 2026-11-28 (v32.0.0): Wired live Gemini Rambler+ active-keyboard Bangla Academy script prompt injection into `RamblerCustomInstructionRules.applyToBundle` + per-mic-tap keyboard sync in `captureSessionContext` (pure Bangla & Mixed Bangla+English fluent directly from Gemini; English untouched), made `GboardRamblerBanglaLexicon` 100% non-blocking (0ms dictation delay, lean 89,556-word set loading in <60ms), fixed `সব-i` enclitic order + Unicode dashes in `GboardRamblerSentenceLang` & `GboardRamblerBanglaNormalizer`, fixed `হৈতেচে`→`হচ্ছে`/`বানান তা`→`বানানটা`/`ঠিকমত`→`ঠিকমতো`, and optimized `settings-previews` (4.55MB → 0.89MB) to slim the APK by ~3.9MB with all 60 patches intact.
- 2026-11-28 (v31.9.0): Built full-language 190,405-word offline Bengali orthography & phonetic-skeleton engine (`GboardRamblerBanglaLexicon` + `GboardRamblerBanglaLexiconData` generated by `scripts/build_bangla_lexicon.py` from OpenBangla GPL-3.0 + LibreOffice `bn_BD` GPL-2.0+ + HermitDave FrequencyWords MIT/CC-BY-SA) with Level-1 homophone snap, Level-2 aspiration/`ব্য`↔`বে`/geminate snap, and agglutinative suffix repair; fixed Android 14–16 in-app updater `PackageInstaller` BAL suppression by moving APK staging off the UI thread and switching to an explicit package-scoped `PendingIntent.getBroadcast` foreground `BroadcastReceiver` + 10s watchdog + `MediaStore.Downloads` fallback.
- 2026-11-28 (v31.8.0): Added `GboardRamblerBanglaNormalizer` post-LLM & post-ASR Bengali orthography engine running on 100% of Bengali commits (removed `!containsLatin` early skip), fixed `-i` enclitic (`-আই` -> `ই` / `সবকিছুই`), expanded `EXCEPTIONS` (120+ `shob*`/`bujh*`/`bhalo*`/`shundor*`/`shomoy*` rules, fixed double-nukta strings) & `CURATED_BANGLA_LOANS` (+34 natural loanwords: `হোয়াটেভার`, `ফোনেটিকস`, `রাইট নাও`, etc.), strengthened `ALL_BANGLA_SCRIPT_RULE` with Bangla Academy spelling + Bengali dari (`।`), added full screenshot regression tests, and published `v31.8.0` for in-app OTA update testing.
- 2026-11-28 (v31.7.0): Redesigned `Patches` UI with Rambler Bangla's own Deep Navy / Ocean / Amber visual identity (hero card, `16dp` bordered cards, amber-bar uppercase section headers, zero upstream circular icon badges), moved `@Mention & Email Strip` (`GboardAtMentionSettingsFeature`), `AMOLED Dark Keyboard`, and `Hide launcher icon` to direct 1-tap toggles under `Patches → Keyboard`, moved `Quick-paste direct clipboard chip` alongside `Drag-to-reorder clips` under `Patches → Clipboard`, kept `Rambler Enhancements` strictly voice-focused (`voiceEntries()`), hardened explicit `targetPackage`+`targetClass` on `Settings → About → App auto-updates`, regenerated `GboardSettingsSearchIndexData.java`, and updated README/Pages/SVGs/Morphe manifests.
- 2026-11-28 (v31.6.0): Moved App Auto-Updates under `Settings → About → App updates` (`GboardAboutPageResourcePatch` + `RamblerEnhancementsActivity.SECTION_UPDATES`), redesigned the `Patches` tab into 4 Rambler Bangla sections (`Keyboard`, `Voice & Smart Input`, `Clipboard & Sharing`, `System & Preferences`), moved `AMOLED Dark Keyboard (#000000)`, `Hide launcher icon`, and `Clipboard drag-to-reorder` out of `Rambler Enhancements` into `Patches` via Direct-Boot-safe `GboardRamblerKeyboardPrefs`, regenerated `GboardSettingsSearchIndexData.java`, and updated README/Pages/SVGs/Morphe manifests.
- 2026-11-28 (v31.5.0): Fixed Pure Bangla narration spellings (`CURATED_BANGLA_LOANS` 70+ natural Bengali loanwords + Avro Tier-1 priority in `layout == 1` + systematic `cleanCmuLoanSpelling` across 17,841 CMUdict entries + hyphenated Bengali enclitics `সব-i` -> `সব-ই`), added SHA-256 verified In-App GitHub Auto-Updater (`RamblerAutoUpdater` + `PackageInstaller` + `REQUEST_INSTALL_PACKAGES`), and added beginner-friendly 2-Minute Setup Guide to README & GitHub Pages.
- 2026-11-28 (v31.4.0): Implemented true 3-keyboard active-mode Rambler dictation (`English (US)` = English/phonetic Latin, `বাংলা` = 100% Bangla, `abc → বাংলা` = clause-aware intra-sentence Mixed Bangla + English across both `GboardRamblerLiteScriptRuntime` LLM prompt and `GboardRamblerScriptFix` / `GboardRamblerSentenceLang` post-ASR using live `Lpev`/`ImeDef` detection; fixed `containsBengali` bailout & disabled `GboardRamblerLayoutPair` default English hijacking), added adaptive Rambler Bangla (`র`) app logo (`ic_rambler_bangla_launcher`) and live Hide launcher icon toggle (Issue #39), updated homepage/Pages/credits, and responded to Issues #19 and #39.
- 2026-11-28 (v31.3.1): Fixed ART `VerifyError` crash in `Lrmt;-><init>` caused by R8 reusing `p1` (`Context`) as an `int` before `return-void` (switched AMOLED toggle check to zero-arg `RamblerEnhancementsSettings.isAmoledDarkKeyboardEnabled()`), added clobbered-`p1` unit test, strict JADX clean-decompile checks, and real ART `cmd package compile -m verify -f` + live IME activation check in `android-smoke.yml`.
- 2026-11-27 (v31.3.0): Added live in-app Settings toggle for `AMOLED Dark Keyboard` (default OFF so stock dark gray contrast stays normal) and persistent 4-direction `Clipboard Drag-to-Reorder` (`fqi` `ItemTouchHelper` patch — 60 patches total), updated GitHub homepage & SVGs, maintainer-signed APK (`679cfdec...`) + API 35 KVM smoke test.
- 2026-11-27 (v31.2.0): Replaced floating `@` overlay with true native Gboard
  suggestion-strip integration (`pbh` / `pbo` / `owu` / `phr` candidate pipeline;
  zero white box; inherits AMOLED/Material You/Frosted Glass/Custom themes +
  native drag-up-to-remove), kept 100% personalized standalone `@` learning from
  v31.1.0, signed via persistent maintainer certificate (`679cfdec...`), passed
  CI (`#45901580767`), Static suite (`#45901580798`), and Android 15 KVM smoke
  test (`#45902128012`), merged PR #33 (`f4f0123`), published `v31.2.0`, and
  synced `README.md`, `docs/index.html`, `docs/PROJECT_BRAIN.md`, and `HANDOFF.md`.
- 2026-11-27 (v31.1.0): Made `@` suggestions 100% personalized (no static
  standalone defaults; learns on space/punctuation, Send/Enter, field switch,
  hide, and voice dictation; manual add dialog in Settings), switched APK
  release signing to persistent maintainer key (`679cfdec...`) via
  `private-test-build.yml`, merged PR #32 (`efe1b6b`), and published `v31.1.0`.

- 2026-11-27 (v31.0.0): Fixed Rambler+ activation root cause (`enable_agentic_dictation`
  unconditionally true in `GboardRamblerStockPolicy` + `RamblerFlagRuntime`), wired live
  active Gboard locale (`fhv.w()`) into `GboardRamblerScriptFix` with EN/BN pairing
  default ON, integrated `johninnld/nl-morphe-patches` Gboard 18.5.4 features (`AMOLED
  Dark Keyboard`, `Rambler Toolbar & Revert Extras`, `Hidden Flags Override`), added
  SwiftKey-style `At-Mention & Email Strip Suggestions` (-> 59 Morphe patches total),
  updated in-app author to `muhib-karim`, preserved full license-compliant
  upstream attribution across repo docs, refreshed homepage (`README.md` + `docs/index.html`),
  verified on Colab + GitHub Actions CI + Android 15 KVM emulator, and cut `v31.0.0`.
- 2026-11-27: Unified Morphe patch suite v30.0.0 (`feat/morphe-unified-v30`):
  merged all 46 `jasonwu1994/Gboard-patches` v4.5.0 patches + all 7
  `abotmaker/gboard-rambler-enhancements` v1.3.4 patches + 2 new Rambler Bangla
  18.5.4 Morphe patches with full V29.5 phonetic/multilingual/loanword runtime
  and native Settings UI. Built & verified `patches-30.0.0.mpp` and patched
  Gboard 18.5.4 APK via Morphe CLI on Colab, ran all Gradle/Python/emulator tests,
  updated credits (`ATTRIBUTION.md`, `THIRD-PARTY-NOTICES.md`, `NOTICE`),
  `SKILLS_USED.md`, and cut release `v30.0.0`.
- 2026-11-15: scan_fingerprints fail-closed abort, verify_apk.sh static-suite
  gate (21 -> 22 checks), bootstrap_tools.sh header correction. Local
  verification: 88 Python tests, static suite 22/22. Delivered as unmerged
  PR #27, stacked on #26.
- 2026-11-15: Bumped pinned guava 27.1-android to 33.8.0-android and
  failureaccess 1.0.1 to 1.0.3 (version from guava-parent pom). Upstream .sha1
  matched; re-pinned only those two sha256 lines by hand. Local verification:
  bootstrap verify, static suite 22/22, 88 Python tests OK.

- 2026-11-10: Fixed the CI pass gate and added its self-test (1 commit).
- 2026-11-10: Production-grade pass, phase 2 (10 commits): patcher fail-open
  fixes with unit tests, `verify_apk.sh` exit codes, `score.py` default
  baseline, `bootstrap_tools.sh` download handling, `ci.yml` SHA pins and
  self-test step, onboarding-probe URL allowlist, README known limitations,
  user-guide environment variables, this file. Not pushed.
- 2026-11-10: After review on PR #23, fixed the APK URL host parsing in the
  three emulator workflows and added `url_allowlist_selftest.sh` (1 commit).
  Not pushed.

- 2026-11-29 (v32.5.0 build): Fixed `GboardSwiftKeyRuntimeTest` Shift transitions to mirror native Gboard (CASE_TITLE→CASE_NONE on a late second tap, not Caps Lock); strip re-casing now skips emoji/ideographs via `RamblerSwiftKeyStripCase.isRecasable`; `RamblerAtMentionStripRuntime.NativeMentionTag` gained `stripCase` + word-length fields so tapping a re-cased suggestion rewrites only the touched word and then clears Shift. Colab build: 60/60 patches, `patches-32.5.0.mpp` + unsigned APK built, JADX clean for every SwiftKey class.
- 2026-11-29 (v32.5.0 waveform fix): `RamblerWaveformRuntime` cached reflection handles in one shared slot, so a second light-bar drawable class (Gboard tracking vs final view) could overwrite it with nulls and silently fall back to Gboard's plain bar — now keyed per class in a `ConcurrentHashMap` and never poisoned by a failed lookup. Also emit a build-time warning when no Rambler feature patch is selected (bytecode hooks + settings Activity absent, so Rambler+ shows the stock light bar) and state that rule in the waveform settings summary.

- 2026-11-29 (v32.6.0): Added `GboardMigrationBundle` (one ZIP: `manifest.json` + `patches.json` + `rambler.json` + `gboard-data.zip`, fail-closed on unknown format/newer schema/no-payload) and `GboardMigrationCoordinator` (one-tap export/import on Backup & Restore; Rambler codec reached reflectively across modules). Tests: `GboardMigrationBundleTest`.

- 2026-11-29 (v32.6.1 blank-bar fix): `RamblerWaveformRuntime.maybeDraw` returned `true` (which
  makes the patcher skip Gboard's own draw) even when the Hex renderers silently painted nothing
  because `sim.getOpacity() * externalOpacity <= 0.002f`. Both renderers now return a boolean
  "painted" result that `maybeDraw` forwards, and a near-zero reflected `globalAlpha` is read as
  "no external fade" instead of a permanently invisible session. Root cause of the S10+ report
  where the light bar was completely blank in both light and dark mode. Regression test:
  `zeroExternalAlphaNeverSuppressesGboardsOwnBar`.
- 2026-11-29 v32.6.2: S10+ (Android 12) had no waveform because Gboard gates its RuntimeShader
  light bar on API 33. Added an API < 33 host (`RamblerLegacyWaveformRuntime`/`Drawable`) driven
  from the controller lifecycle; fail-closed resolution; idle self-stop after 30 s.
- 2026-11-30 v32.6.2: Android 10-12 had no waveform because Gboard gates its RuntimeShader light
  bar on API 33. Added an API<33 host driven from the controller lifecycle; 6 regression tests;
  .mpp released. Signed APK still blocked on the stock Gboard 18.5.4 input.
- 2026-11-30 v32.6.3: SwiftKey Shift casing never reached the suggestion strip because
  `RamblerAtMentionStripRuntime.isStripFeatureActive` only allowed @-mentions/shortcuts (both
  default off). Shift casing now activates the strip, and every tap advances lower→Title→UPPER
  instead of requiring a sub-300 ms second tap.
- 2026-11-30 v32.6.3: SwiftKey Shift casing was gated behind @-mentions/shortcuts (default off);
  now activates the strip itself, and every tap cycles lower→Title→UPPER.
- 2026-11-30 v32.6.3 APK: signed APK published alongside the .mpp via private-test-build;
  in-app updater resolves the digest. Stock input came from APKPure (verified Google-signed).
- 2026-11-30 v32.6.4: "Gboard Default" was blank on Android 10-12 because stock Gboard has no
  light bar below API 33. Added `GboardDefaultBarRenderer` used only on the legacy path;
  API 33+ untouched. Also recorded: the AI writing tool being greyed out in airplane mode is
  Google's cloud feature, not a patch behaviour.
- 2026-11-30 v32.6.4: stock-style bar for Gboard Default on API<33; Shift casing refreshes every
  step. Signed APK published and updater verified.
- 2026-11-30 v32.6.5: whole-strip recasing (`RamblerSwiftKeyStripRecase`, reflective candidate-list
  discovery, fail-closed) + new `stock_gradient` listening style using Gboard's own GLIF stops.
  Verified by reading Pixelboard/GboardWu/nl-morphe/abotmaker repos: NO extra listening animations
  exist anywhere; only 3 styles ever existed, plus these stock looks.
- 2026-11-30 v32.6.5: whole-strip recasing + GLIF gradient listening style; .mpp and signed APK
  published, updater verified.
- 2026-11-30 v32.6.6: proved from the APK that Gboard's rendered candidate list is unreachable
  (no List field on AbstractRamblerUiController or any helper it holds: psy/fkl/fkw/qcl/pbw/oxg),
  so in-place re-casing can never work. The strip now offers all three casings of the touched word
  at once instead of one cycling entry.
- 2026-11-30 v32.6.6: strip offers every casing at once; candidate-list reachability disproved
  statically; .mpp + signed APK published and updater verified.
- 2026-11-30 v32.6.7: strip keeps Gboard's suggestions, casings appended after; blank-on-3rd-tap
  fixed. Literal SwiftKey recasing proven unreachable in 18.5.4.
- 2026-11-30 repo sync: README + docs/index.html now advertise v32.6.7 and the release history
  covers v32.6.0–v32.6.7; patches-list.json version corrected (was stale at 32.4.0). Build scripts
  must copy `patches/build/patches-list.json`, not the repo copy — the repo copy was being shipped
  for several releases.
- 2026-11-30 v32.6.8: SwiftKey Mode is fully inert when switched off — one-shot strip restore then
  early return; Shift-casing toggle labelled EXPERIMENTAL in EN + zh-Hant. .mpp + signed APK
  published (sha256 686313b3… / 0b69371f…), updater URL 200.
- 2026-11-30 v32.6.9: disable-restore scoped to casing candidates only (guarded by
  `hasMutations`), so @-mention / numeral / shortcut strips are untouched and stay on their own
  switches; docs consolidated to one Status block. Published .mpp (sha256 7349ebd7…) + signed APK
  (sha256 4f67adcf…), updater URL 200.
- 2026-11-30 v32.6.10: trailing space after an applied re-cased suggestion + new "Space after an
  applied suggestion" switch (default on). Search index regenerated and committed.
- 2026-12-01 v32.7.0: dictation harness (353 utterances), lexicon generator fix (জোরে), measured
  context-repair design, personalization patch withdrawn as unverified. .mpp + signed APK published.
- 2026-12-01 v32.8.0: lexicon +55,001 inflected forms (OOV 6.02%→2.08%), Voice correction list flags
  forced (6/6), upstream audit settled the personalization question. .mpp + signed APK published.
- 2026-12-01 v32.8.1: dictionary ceilings (contacts 1000→100, dictionary 500) after a measured
  1004-entry contact-name blowout. .mpp + signed APK published. Next: Auto-Learn From My Fixes.
- 2026-12-01 v32.9.0: Auto-Learn From My Fixes (opt-in, two-correction rule, 500 ceiling, 5/session).
  .mpp + signed APK published; 13 Java tests verified in CI.
- 2026-12-02 v32.10.0: Bangla dictation spelling overhaul (`GboardRamblerBanglaLexicon`
  `skeleton2`/jofola pre-pass, colloquial `-সি/-সে/-সো` verbs, `-েরতা → -েরটা`, `্রো`-only `-ো`
  strip, suffix protection, 80 ms voice preload wait; word-bounded/context `GboardRamblerBanglaNormalizer`;
  Banglish & CMUdict loanword rules; updated Gemini/JetsonLite instructions), Auto-Learn
  surrounding-text binding (`Lpcn;->l`/`Lpdx`) + lifecycle hooks, and 100 contact-cap wording sync;
  PR #68 (`c547217`) merged, `patches-32.10.0.mpp` (`a13cdde4…`) + signed APK (`aa7fdce4…`) +
  `SHA256SUMS.txt` published (HTTP 200); CI/unit/JADX green, physical-device verification pending.
- 2026-12-02 v32.11.0: Upstream `jasonwu1994` v4.6.0 Gboard 18.5.4 battery & screen-rotation fixes (`isRamblerSelectedForProcess()`, `250 ms` deactivation delay, SBG check caching), opt-in Dictation Haptics (`RamblerDictationHaptics`), Auto-Learn + Haptics backup/restore (`RamblerBackupManager`), zero-allocation Shift-recase cache (`NO_LIST_CONTROLLERS`), privacy/path cleanup + metadata/privacy CI guards (`138` Python tests), and Gradle `-Xmx3g` CI fix; PR #70 (`90cbcc5`) merged, `patches-32.11.0.mpp` (`18bb2f31…`) + signed APK (`f96bffff…`) + `SHA256SUMS.txt` published (`2026-12-02T08:00:19Z`, all HTTP 200), CI/Colab 60/60/DEX (`26,862` unique classes, `0` duplicates, `0` privacy hits) verified; physical-device verification pending.
- 2026-12-02 v32.11.1: Velar nasal (`ng + vowel → ঙ্গ`) transliteration (`GboardRamblerScriptFix`, keeping `-গুলো`/`-গুলা`), systemic OOV nasal-conjunct / medial-`আ`/`অ` / Romanized `া` & guarded noun classifier (`-তা* → -টা*`, keeping verbs like `বলতা` & abstract `-তা` nouns) lexicon recovery (`GboardRamblerBanglaLexicon`), and `অ্যাকিউরেট`/`সুন্দরভাবেই`/clause-final `জানি না` normalizer fixes (`GboardRamblerBanglaNormalizer`); PR #72 (`df712e8`) merged, `patches-32.11.1.mpp` (`d5ae1fc6…`) + signed APK (`580bc75e…`) + `SHA256SUMS.txt` published (`2026-12-02T09:03:58Z`, all HTTP 200), CI/Colab 60/60/DEX (`26,862` unique classes, `0` duplicates, `0` privacy hits) verified; physical-device verification pending.
- 2026-12-02 v32.12.0: Final project polish, CI & test hardening (`:extensions:calculator:testDebugUnitTest` & `swiftkey.*` in `ci.yml`, `test_release_metadata.py` doc/SVG/workflow guards, `141` Python tests with `0` `ResourceWarning`s), `60-patch` metadata & Java generic/comment cleanup, and full docs/SVG/website sync (`README.md`, `docs/index.html`, SVGs, `CHANGELOG.md`, licensing/contributor/architecture docs); PR #74 (`3b33dc8`) merged, `patches-32.12.0.mpp` (`18305415…`) + signed APK (`efad16f0…`) + `SHA256SUMS.txt` published (`2026-12-02T09:59:58Z`, all HTTP 200), CI/Colab/DEX (`26,862` unique classes, `0` duplicates, `0` privacy hits) verified; physical-device verification pending.
