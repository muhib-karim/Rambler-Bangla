#!/usr/bin/env bash
# Build a debug-signed Rambler Dev APK from the published v44.0.3 release.
# Package com.aidev2024.ramblerdev installs beside com.aidev2024.ramblerbangla.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
WORK="${RUNNER_TEMP:-/tmp}/rambler-dev-apk"
OUT="$ROOT/out"
RELEASE_URL="https://github.com/muhib-karim/Rambler-Bangla/releases/download/v44.0.3/RamblerBangla-v44.0.3-gboard-18.5.4-arm64-v8a.apk"
RELEASE_SHA256="1145974a5497818f9ed74edab0a68ceaa3ee95440491de1f2389e2e520d6f714"
APKTOOL_URL="https://github.com/iBotPeaches/Apktool/releases/download/v2.11.1/apktool_2.11.1.jar"
APKTOOL_SHA256="56d59c524fc764263ba8d345754d8daf55b1887818b15cd3b594f555d249e2db"

rm -rf "$WORK" "$OUT"
mkdir -p "$WORK" "$OUT"

if [[ -z "${ANDROID_HOME:-}" && -d /usr/local/lib/android/sdk ]]; then
  ANDROID_HOME=/usr/local/lib/android/sdk
fi
: "${ANDROID_HOME:?Android SDK is required}"
BT="$(find "$ANDROID_HOME/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -n 1)"
ANDROID_JAR="$(find "$ANDROID_HOME/platforms" -name android.jar | sort -V | tail -n 1)"
test -x "$BT/d8" && test -x "$BT/apksigner" && test -x "$BT/zipalign" && test -f "$ANDROID_JAR"

curl -fsSL --retry 3 -o "$WORK/base.apk" "$RELEASE_URL"
echo "$RELEASE_SHA256  $WORK/base.apk" | sha256sum --check --strict

curl -fsSL --retry 3 -o "$WORK/apktool.jar" "$APKTOOL_URL"
echo "$APKTOOL_SHA256  $WORK/apktool.jar" | sha256sum --check --strict
curl -fsSL --retry 3 -o "$WORK/bzip2.jar" "https://repo1.maven.org/maven2/org/itadaki/bzip2/0.9.1/bzip2-0.9.1.jar"

python3 - "$WORK/base.apk" "$WORK/classes7.dex" <<'PY'
import sys, zipfile
apk, dest = sys.argv[1], sys.argv[2]
open(dest, "wb").write(zipfile.ZipFile(apk).read("classes7.dex"))
PY
"$BT/dexdump" -d "$WORK/classes7.dex" > "$WORK/classes7.dump"
python3 - "$WORK/classes7.dump" "$WORK/RamblerOfflineNativeManifest.java" <<'PY'
import sys
dump, dest = sys.argv[1], sys.argv[2]
lines = open(dump, errors="ignore").read().splitlines()
values = {}
inside = False
name = None
for line in lines:
    if "Class descriptor" in line and "RamblerOfflineNativeManifest" in line:
        inside = True
        continue
    if inside and line.startswith("  Class descriptor"):
        break
    if not inside:
        continue
    if "name          :" in line:
        name = line.split(":", 1)[1].strip().strip("'")
    elif "value         :" in line and name:
        values[name] = line.split(":", 1)[1].strip().strip('"')
        name = None
needed = ["ABI","SHERPA_VERSION","ORT_LIB","ORT_ASSET","ORT_SHA256","SHERPA_LIB","SHERPA_ASSET","SHERPA_SHA256","BRIDGE_LIB","BRIDGE_ASSET","BRIDGE_SHA256","HEXSPEECH_LIB","HEXSPEECH_ASSET","HEXSPEECH_SHA256","HEXLLM_LIB","HEXLLM_ASSET","HEXLLM_SHA256"]
missing = [k for k in needed if k not in values]
if missing:
    raise SystemExit("native manifest missing " + ",".join(missing))
body = ["package dev.abotmaker.ramblerenhancements;", "public final class RamblerOfflineNativeManifest {"]
for key in needed:
    body.append(f'    public static final String {key} = "{values[key]}";')
body += ["    private RamblerOfflineNativeManifest() {}", "}", ""]
open(dest, "w").write("\n".join(body))
PY

SRC="$ROOT/extensions/rambler-enhancements/src/main/java"
mkdir -p "$WORK/config" "$WORK/classes"
javac --release 17 -encoding UTF-8 -cp "$ANDROID_JAR" -d "$WORK/config" \
  "$SRC/dev/abotmaker/ramblerenhancements/RamblerDynamicConfig.java"
find "$SRC" -name '*.java' ! -name 'RamblerDynamicConfig.java' > "$WORK/sources.txt"
echo "$WORK/RamblerOfflineNativeManifest.java" >> "$WORK/sources.txt"
javac --release 17 -encoding UTF-8 -cp "$ANDROID_JAR:$WORK/bzip2.jar:$WORK/config" -d "$WORK/classes" @"$WORK/sources.txt"
find "$WORK/classes" -name '*.class' > "$WORK/classes.list"
mkdir -p "$WORK/dex"
# shellcheck disable=SC2046
"$BT/d8" --min-api 26 --release --output "$WORK/dex" --lib "$ANDROID_JAR" $(cat "$WORK/classes.list") "$WORK/bzip2.jar"

java -jar "$WORK/apktool.jar" d -s -f -o "$WORK/decoded" "$WORK/base.apk"
cp "$WORK/dex/classes.dex" "$WORK/decoded/classes7.dex"
python3 - "$WORK/decoded/classes5.dex" <<'PY'
import hashlib, sys, zlib
path = sys.argv[1]
data = bytearray(open(path, "rb").read())
old, new = b".keyboard-clipboard-item", b".keyboard-clipboard-skip"
if len(old) != len(new) or data.count(old) != 1:
    raise SystemExit("clipboard token was not the expected single classes5 string")
data = bytearray(data.replace(old, new))
data[12:32] = hashlib.sha1(data[32:]).digest()
data[8:12] = (zlib.adler32(data[12:]) & 0xffffffff).to_bytes(4, "little")
open(path, "wb").write(data)
PY
python3 - "$WORK/decoded" <<'PY'
from pathlib import Path
import sys
root = Path(sys.argv[1])
old, new = "com.aidev2024.ramblerbangla", "com.aidev2024.ramblerdev"
for rel in ["AndroidManifest.xml", "res/xml/setting_about.xml", "res/xml/settings_legacy.xml", "res/xml/settings.xml"]:
    path = root / rel
    text = path.read_text(encoding="utf-8")
    if old not in text:
        raise SystemExit(f"{rel} does not contain the release package")
    path.write_text(text.replace(old, new), encoding="utf-8")
strings = root / "res/values/strings.xml"
text = strings.read_text(encoding="utf-8")
label = '<string name="gboard_patches_app_display_name">Rambler Bangla</string>'
if label not in text:
    raise SystemExit("launcher label missing")
strings.write_text(text.replace(label, '<string name="gboard_patches_app_display_name">Rambler Dev</string>'), encoding="utf-8")
PY

java -jar "$WORK/apktool.jar" b -o "$WORK/unsigned.apk" "$WORK/decoded"
"$BT/zipalign" -P 16 -f 4 "$WORK/unsigned.apk" "$WORK/aligned.apk"
keytool -genkeypair -keystore "$WORK/dev.jks" -alias ramblerdev -keyalg RSA -keysize 2048 -validity 30 \
  -storepass ramblerdev -keypass ramblerdev -dname "CN=Rambler Dev, OU=Dev, O=Rambler Bangla, C=AU" >/dev/null
"$BT/apksigner" sign --ks "$WORK/dev.jks" --ks-pass pass:ramblerdev --key-pass pass:ramblerdev \
  --out "$OUT/rambler-bangla-dev-side-by-side.apk" "$WORK/aligned.apk"
"$BT/apksigner" verify "$OUT/rambler-bangla-dev-side-by-side.apk"
"$BT/aapt" dump badging "$OUT/rambler-bangla-dev-side-by-side.apk" | grep -F "package: name='com.aidev2024.ramblerdev'"
"$BT/aapt" dump badging "$OUT/rambler-bangla-dev-side-by-side.apk" | grep -F "application-label:'Rambler Dev'"
sha256sum "$OUT/rambler-bangla-dev-side-by-side.apk" | tee "$OUT/SHA256.txt"
