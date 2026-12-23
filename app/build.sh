#!/usr/bin/env bash
# znode v58 — scripted manual build (fallback; Gradle is primary, see
# ../GRADLE-BUILD.md). No Android Studio needed. All tools free.
# Requires: JDK 17 (JAVA_HOME), Android SDK build-tools 34.0.0 + platform
# android-34 (ANDROID_SDK), and ZNODE_KS_PASS for the signing keystore.
set -euo pipefail
cd "$(dirname "$0")"
ROOT="$(cd .. && pwd)"
: "${JAVA_HOME:?set JAVA_HOME to a JDK 17}"
: "${ANDROID_SDK:?set ANDROID_SDK to your Android SDK}"
: "${ZNODE_KS_PASS:?set ZNODE_KS_PASS (keystore password; keep it safe)}"
export PATH="$JAVA_HOME/bin:$PATH"
BT="$ANDROID_SDK/build-tools/34.0.0"
ANDROID_JAR="$ANDROID_SDK/platforms/android-34/android.jar"
OUT="$PWD/build"

echo "== decode binary assets (stored base64 so the repo stays text) =="
# artwork -> res/, vendored AndroidX jars -> deps/
find assets-base64 -name '*.b64' ! -path 'assets-base64/deps/*' | while read -r f; do
  rel="${f#assets-base64/}"; rel="${rel%.b64}"
  mkdir -p "res/$(dirname "$rel")"
  base64 -d "$f" > "res/$rel"
done
mkdir -p deps
for f in assets-base64/deps/*.jar.b64; do
  base64 -d "$f" > "deps/$(basename "${f%.b64}")"
done

rm -rf "$OUT"
mkdir -p "$OUT/compiled-res" "$OUT/classes" "$OUT/dex"

echo "== aapt2 compile resources =="
"$BT/aapt2" compile --dir res -o "$OUT/compiled-res/res.zip"
echo "== aapt2 link =="
"$BT/aapt2" link -o "$OUT/app-unsigned.apk" \
  -I "$ANDROID_JAR" --manifest AndroidManifest.xml \
  "$OUT/compiled-res/res.zip" --java "$OUT/gen"

echo "== javac =="
find src "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
javac -encoding UTF-8 -source 11 -target 11 -classpath "$ANDROID_JAR:$PWD/deps/webkit-classes.jar:$PWD/deps/annotation-1.8.1.jar:$PWD/deps/annotation-experimental-classes.jar" \
  -d "$OUT/classes" @"$OUT/sources.txt"

echo "== d8 =="
"$BT/d8" --min-api 28 --lib "$ANDROID_JAR" \
  --output "$OUT/dex" $(find "$OUT/classes" -name '*.class') \
  "$PWD/deps/webkit-classes.jar" "$PWD/deps/annotation-experimental-classes.jar"

echo "== package dex into apk =="
cd "$OUT/dex" && zip -q "$OUT/app-unsigned.apk" classes*.dex && cd "$OLDPWD"
echo "== zipalign =="
"$BT/zipalign" -f 4 "$OUT/app-unsigned.apk" "$OUT/app-aligned.apk"

echo "== sign =="
KEYSTORE="${ZNODE_KEYSTORE:-$ROOT/znode.keystore}"
if [ ! -f "$KEYSTORE" ]; then
  echo "Generating $KEYSTORE — BACK IT UP; updates need the same key."
  keytool -genkeypair -keystore "$KEYSTORE" -alias znode \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass "$ZNODE_KS_PASS" -keypass "$ZNODE_KS_PASS" \
    -dname "CN=znode, O=znode, C=BD"
fi
"$BT/apksigner" sign --v1-signing-enabled true --v2-signing-enabled true \
  --ks "$KEYSTORE" --ks-pass "pass:$ZNODE_KS_PASS" \
  --key-pass "pass:$ZNODE_KS_PASS" \
  --out "$ROOT/znode.apk" "$OUT/app-aligned.apk"

echo "== verify =="
"$BT/apksigner" verify --verbose "$ROOT/znode.apk"
"$BT/aapt2" dump badging "$ROOT/znode.apk" | head -n 8
ls -lh "$ROOT/znode.apk"
