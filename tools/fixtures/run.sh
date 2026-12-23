#!/usr/bin/env bash
# znode fixture tests: compile pure extraction + decision helpers with
# android.jar on the classpath (stub types only, nothing runs on
# Android) and run cases.json on the JVM. No APK build.
# Needs JDK 17 (JAVA_HOME or java on PATH) and an Android SDK with
# platform android-34 (ANDROID_SDK or ANDROID_HOME).
# Prefer ./gradlew :app:fixtureTest, which builds the R class first.
set -euo pipefail
cd "$(dirname "$0")"
ROOT="$(cd ../.. && pwd)"
if [ -n "${JAVA_HOME:-}" ]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
SDK="${ANDROID_SDK:-${ANDROID_HOME:-}}"
: "${SDK:?set ANDROID_SDK or ANDROID_HOME to your Android SDK}"
ANDROID_JAR="$SDK/platforms/android-34/android.jar"
SRC="$ROOT/app/src/com/shafayat/javrimulti"
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT

# Binary jars are stored base64 in this repo; decode any that are missing.
mkdir -p "$ROOT/app/deps" deps
for f in "$ROOT"/app/assets-base64/deps/*.jar.b64; do
  jar="$ROOT/app/deps/$(basename "${f%.b64}")"
  [ -f "$jar" ] || base64 -d "$f" > "$jar"
done
[ -f deps/json-20240303.jar ] || base64 -d deps/json-20240303.jar.b64 > deps/json-20240303.jar

# R class source: manual build writes app/build/gen/.../R.java; the Gradle
# build (app/build-gradle) produces an R.jar instead. Use whichever is
# newest so a stale R.java never shadows fresh Gradle resources.
R_JAVA="$ROOT/app/build/gen/com/shafayat/javrimulti/R.java"
R_JAR="$(find "$ROOT/app/build-gradle" -name 'R.jar' -path '*release*' 2>/dev/null | head -n 1 || true)"
R_CP=""; R_SRC=()
if [ -n "$R_JAR" ] && { [ ! -f "$R_JAVA" ] || [ "$R_JAR" -nt "$R_JAVA" ]; }; then
  R_CP=":$R_JAR"
elif [ -f "$R_JAVA" ]; then
  R_SRC=("$R_JAVA")
else
  echo "No R class found: run ./gradlew :app:fixtureTest (does this" >&2
  echo "for you) or the manual app/build.sh first." >&2
  exit 1
fi
javac -encoding UTF-8 -classpath "$ROOT/tools/fixtures/deps/json-20240303.jar:$ANDROID_JAR:$ROOT/app/deps/webkit-classes.jar:$ROOT/app/deps/annotation-1.8.1.jar:$ROOT/app/deps/annotation-experimental-classes.jar$R_CP" -d "$OUT" \
  "$SRC/ReplyCleaner.java" "$SRC/ReplyExtractor.java" \
  "$SRC/Diagnostics.java" "$SRC/UpdateCheck.java" \
  "$SRC/Downloads.java" "$SRC/Ui.java" "$SRC/Theme.java" \
  "$SRC/TopToast.java" "$SRC/ZnodeFileProvider.java" \
  "$SRC/Icons.java" "$SRC/DownloadCancelReceiver.java" \
  "$SRC/SelfTest.java" "$SRC/SlotStore.java" "$SRC/TeamStore.java" \
  "$SRC/TeamLinkStore.java" "$SRC/EngineProfiles.java" \
  "$SRC/HeadlessTeamEngine.java" "$SRC/UsageStore.java" \
  "$SRC/Phase6.java" "$SRC/Phase7.java" "$SRC/DataDb.java" "$SRC/BackupData.java" "$SRC/TeamPower.java" "$SRC/ProbeStore.java" "$SRC/Slot1Activity.java" \
  "$SRC/Slot2Activity.java" "$SRC/Slot3Activity.java" \
  "$SRC/Slot4Activity.java" "$SRC/Slot5Activity.java" \
  "$SRC/Slot6Activity.java" "$SRC/BaseSlotActivity.java" \
  "$SRC/AvatarView.java" "$SRC/DownloadBubble.java" \
  "$SRC/TapCapture.java" "$SRC/V53.java" "$SRC/V54.java" "$SRC/V55.java" "$SRC/V56.java" "$SRC/V58.java" "$SRC/MuseWebEngine.java" "$SRC/SilentUsage.java" "$SRC/SakugaUi.java" "$SRC/NavigationStack.java" "$SRC/IdentityCapture.java" "$SRC/TeamJobCoordinator.java" "$SRC/BridgeHookBuilders.java" "$SRC/DownloadsFacade.java" "$SRC/WebViewFactory.java" "$SRC/V47.java" "$SRC/V49.java" "$SRC/V50.java" "$SRC/DownloadPolicy.java" "$SRC/WarmAgentCache.java" "$SRC/UsageNav.java" "$SRC/UsageCoordinator.java" \
  "$SRC/AgentActivity.java" \
  "${R_SRC[@]}" \
  stubs/com/shafayat/javrimulti/MainActivity.java \
  FixtureTest.java
java -classpath "$OUT:$ROOT/tools/fixtures/deps/json-20240303.jar:$ANDROID_JAR:$ROOT/app/deps/webkit-classes.jar" FixtureTest cases.json
