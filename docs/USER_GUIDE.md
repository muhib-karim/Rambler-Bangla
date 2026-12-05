# User guide

Welcome to **Rambler Bangla (`v37.1.0`)** — a Bengali-first voice typing & Gboard power-patch suite built on **Morphe 2.1** for Gboard `18.5.4`.

## Contents

- [Quick install](#quick-install)
- [3-Keyboard Bangla dictation setup](#3-keyboard-bangla-dictation-setup)
- [Features & where settings live](#features--where-settings-live)
- [Troubleshooting](#troubleshooting)
- [Legacy Gboard 18.3.1 standalone patcher](#legacy-gboard-1831-standalone-patcher)

---

## Quick install

Choose either install path — both install **Rambler Bangla** side-by-side (`com.aidev2024.ramblerbangla`) without replacing stock Gboard:

1. **Direct APK (Fastest):** Download `RamblerBangla-v37.1.0-gboard-18.5.4-arm64-v8a.apk` from the [Latest Release](https://github.com/muhib-karim/Rambler-Bangla/releases/latest) and install it. Signed consistently by the maintainer certificate so future in-app updates under **Settings → About → App updates** verify `SHA256SUMS.txt` and update in-place.
2. **Self-Patch via Morphe Manager:** Install [Morphe Manager](https://morphe.software), tap [Add Patch Source to Morphe](https://morphe.software/add-source?github=muhib-karim/Rambler-Bangla&name=Rambler%20Bangla&app=com.google.android.inputmethod.latin&appName=Gboard) (or paste `https://raw.githubusercontent.com/muhib-karim/Rambler-Bangla/main/patches-bundle.json`), pick an official Gboard `18.5.4.993608717-release-arm64-v8a` APK you obtain yourself, select patches, and tap **Patch**.

---

## 3-Keyboard Bangla dictation setup

1. Enable **Rambler Bangla** in Android **System → Languages & input → On-screen keyboard**.
2. Open **Rambler Bangla → Settings → Languages → Add keyboard** and keep only these three keyboards (`Bangla (Latin)` is not needed):
   - **`English (US)` → `QWERTY`**
   - **`বাংলা (বাংলাদেশ)` → `বাংলা`**
   - **`বাংলা (বাংলাদেশ)` → `abc → বাংলা`**
3. Open **Rambler Bangla → Settings → Voice typing** and turn on **Rambler+**.

How dictation behaves by active keyboard:

| Active keyboard | Mode | What happens when you speak |
| --- | --- | --- |
| **`English (US)`** | **English / Phonetic Latin** | Always stays in English / phonetic ASCII Latin — even if you speak Bangla (`ami bhalo achi`). |
| **`বাংলা (বাংলাদেশ)` — `বাংলা`** | **Mode 0 (`০-৯`) / Mode 2 (`0-9`) Pure Bangla** | Outputs instant (`<5 ms`), zero-hallucination Bengali Unicode (`আমি ভালো আছি।`) powered by the offline `150,230`-word Bangla lexicon (full Bangladeshi colloquial verbal paradigms), `20,607` CMUdict-verified English loanwords, compound English G2P, and `RBLM v2` Context LM (`160,000` bigrams + `64,000` skip-bigrams, `63` BanglaBERT-calibrated homophone groups + 2-best Viterbi) — formatting digits as Bengali (`০-৯`) or ASCII (`0-9`) per Settings. |
| **`বাংলা (বাংলাদেশ)` — `abc → বাংলা`** | **Mode 1 — True Mixed Bangla + English** | Converts spoken Bangla words & clauses into **বাংলা** (including English-heavy mixed clauses and hyphenated `-ই`/`-ও`/`-টা` enclitics) while strictly preserving English words, brands, ALL-CAPS acronyms (`OTA`, `API`, `SDK`), URLs, emails, and ASCII digits inside the same sentence. |

---

## Features & where settings live

| Settings path | What's inside |
| --- | --- |
| **Settings → Patches → Keyboard** | **AMOLED Dark Keyboard (#000000)** (default OFF), **SwiftKey Mode** (all sub-toggles OFF by default: session-synced strip Shift case-cycling, smart punctuation space trim, Direct-Boot-safe custom text & clipboard shortcuts, on-device typing stats), **Personalized strip (`@mentions`, `/commands`, emails & numbers)** (`@username`, `/plan`, `/compact`, `42alex@example.com`, native drag-to-remove; ignores URLs/mid-word slashes/paths and stays strictly off in password/PIN/OTP/incognito fields), **Hide launcher icon**, **Appearance & Theme** (Frosted Glass, Custom Theme, Rounded Panel, Spacebar Logo, Emoji Size), **Layout & Toolbar**, and **Typing Tools & Gestures** (Swipeable Top Row, Cursor Trackpad, OCR, Calculator, Shift-Delete, Swipe-Down Dismiss). |
| **Settings → Patches → Voice & Smart Input** | AI Writing Tools, Advanced Voice Typing, Bluetooth Mic, and Language Models. |
| **Settings → Patches → Clipboard & Sharing** | **Drag-to-reorder clips** (atomic two-phase permanent 4-direction reorder inside Pinned/Recent), **Quick-paste chip**, Clipboard retention/columns/Select All, Web Clipboard, and LAN FTP Server. |
| **Settings → Patches → System & Preferences** | Patch UI language, Settings style, Backup & Restore (one-tap full bundle export/import), and Developer options. |
| **Settings → Voice typing → Rambler Enhancements** | Bangla script & Bengali numeral (`০-৯`) toggles, **Personalized strip (`@mentions`, `/commands`, emails & numbers)** (toggle, manual add, browse/remove, clear all), **Hex Waveforms** (Android 10–16), per-app **Instructions & rules**, **Dictation & reliability** (`250 ms` rotation grace, Auto Parallel Retry), opt-in **Dictation Haptics**, **Voice actions / snippets / ReDoS-guarded Find & Replace**, **Voice dictionary + Auto-Learn From Fixes** (two-correction rule, tap **Learned fixes** to pause/promote/delete rules) + **Contact names sync**, **Dictation stats & history**, in-app section back navigation & Hub update banner, and portable **JSON Backup & Restore** (`5 MB` safety cap, including `/commands` & SwiftKey settings). |
| **Settings → About → App updates** | Toggle **Auto-check for updates** or tap **Check for updates now** for single-flight, `SHA256SUMS.txt`-verified in-app updates directly from GitHub Releases (with live Cancel button and rotation-safe installer handoff). |

---

## Troubleshooting

- **Update takes 20–30 seconds after tapping Update:** Normal on Android 12–16 while Android verifies and optimizes an ~88 MB full keyboard package. Wait until Android finishes before reopening settings.
- **Upgrading from `v37.0.0` with a cached offline model:** `v37.0.1+` (including `v37.1.0`) automatically removes any leftover `rambler-neural/` cache directory on startup, freeing the ~248 MB download with no manual action needed.
- **Signature conflict when installing over a previous build:** Builds signed with different keys cannot update in place. Export a backup first (**Settings → Voice typing → Rambler Enhancements → Backup & restore (.json)** or **Settings → Patches → Backup & Restore**), uninstall the mismatched build, install the new build, and import your backup.
- **Unexpected Bengali conversion or spelling:** Turn off **Bangla script correction** temporarily under **Settings → Voice typing → Rambler Enhancements → Rambler Bangla** to compare raw Gboard output against Rambler's post-processor, then report a bug via [Issues](https://github.com/muhib-karim/Rambler-Bangla/issues/new/choose) (without attaching APKs, keystores, or personal data).
- **No `@mentions`, `/commands`, or Auto-Learn in passwords/PINs (or URLs for `/commands`):** Intentional fail-closed privacy protection (`EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING` / password input types). Slash-command suggestions also ignore URLs (`https://...`) and mid-word slashes (`foo/bar`, `2026/12/05`), triggering only on standalone `/` tokens after whitespace or at the start of text.

---

## Legacy Gboard 18.3.1 standalone patcher

For historical standalone patching of Gboard `18.3.1.977415014 beta` (`arm64-v8a`), Rambler Bangla retains `standalone-patcher/dex_patch.py`, `fingerprints/gboard-18.3.1.json`, `extension-src/`, and `scripts/verify_apk.sh`:

```bash
bash scripts/bootstrap_tools.sh && source tools/tool-env.sh
mkdir -p build/ext-classes build/ext-dex
javac -d build/ext-classes \
  extension-src/com/akshaykadam/pixelboard/extension/ramblerlite/GboardRamblerLiteScriptRuntime.java
java -cp tools/r8-8.3.37.jar com.android.tools.r8.D8 --min-api 24 \
  --output build/ext-dex build/ext-classes/com/akshaykadam/pixelboard/extension/ramblerlite/*.class

python3 standalone-patcher/dex_patch.py analyze \
  --apk /path/to/gboard-18.3.1.apk --profile fingerprints/gboard-18.3.1.json
python3 standalone-patcher/dex_patch.py patch \
  --apk /path/to/gboard-18.3.1.apk --out /path/to/out.apk \
  --profile fingerprints/gboard-18.3.1.json --extension-dex build/ext-dex/classes.dex
scripts/verify_apk.sh single /path/to/out.apk --profile fingerprints/gboard-18.3.1.json
```

Exit codes for `dex_patch.py`: `0` on success, `2` on fail-closed abort (`FAIL-CLOSED ABORT: ...`, no APK written), `1` on invalid input/file error. Sign the unsigned output with your own key (or `MiniApkSigner`) before installing.
