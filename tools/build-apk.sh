#!/usr/bin/env bash
# Build the camera APK: the same core/ code the simulator runs, plus the Android
# shell, packaged for an Android 2.3.7 PlayMemories body.
#
# Deliberately no Gradle and no dependency downloads: aapt, javac, d8, zipalign,
# apksigner. v1 signing only — the camera does not understand v2/v3 signatures.
#
# Everything compiles against platforms/android-10/android.jar, which is exactly
# what the camera runs (Android 2.3.7). Not 28, not "latest": using the API 10
# jar is what makes a stray java.nio.file or java.util.stream a compile error
# here instead of a NoClassDefFoundError on a 3-inch screen in the field.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
JAVA_HOME=${JAVA_HOME:-$HOME/toolchains/jdk17}
SDK=${ANDROID_SDK:-${ANDROID_HOME:-$HOME/Android/Sdk}}
BT="$SDK/build-tools/30.0.3"
PLATFORM=${ANDROID_PLATFORM:-android-10}
ANDROID_JAR="$SDK/platforms/$PLATFORM/android.jar"

OUT="$ROOT/out/apk"
KEYSTORE=${ANDROID_KEYSTORE:-$HOME/.keys/photo-transfer.keystore}
KEYPASS=${ANDROID_KEYSTORE_PASSWORD:-photo-transfer-dev}
ALIAS=${ANDROID_KEY_ALIAS:-phototransfer}

# apksigner is a shell wrapper that calls `java` from PATH, so JAVA_HOME alone is
# not enough (the same trap Recipe Lab documents)
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"

for tool in "$JAVA_HOME/bin/java" "$BT/aapt" "$BT/zipalign" "$BT/apksigner" "$BT/lib/d8.jar" "$ANDROID_JAR"; do
  if [ ! -e "$tool" ]; then
    echo "missing: $tool" >&2
    echo "run tools/setup-toolchain.sh, or set JAVA_HOME / ANDROID_SDK" >&2
    exit 1
  fi
done

rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/dex" "$OUT/assets" "$OUT/gen"

# the web UI is the same folder the simulator serves
cp -r "$ROOT/web/." "$OUT/assets/"

echo "== aapt: resources + manifest"
"$BT/aapt" package -f \
  -M "$ROOT/android/AndroidManifest.xml" \
  -S "$ROOT/android/res" \
  -A "$OUT/assets" \
  -I "$ANDROID_JAR" \
  -J "$OUT/gen" \
  -F "$OUT/app.unsigned.apk"

echo "== javac: core + android shell"
{ find "$ROOT/core/src" "$ROOT/android/src" -name '*.java'; find "$OUT/gen" -name '*.java'; } | sort > "$OUT/sources.txt"
"$JAVA_HOME/bin/javac" \
  -source 8 -target 8 -bootclasspath "$ANDROID_JAR" \
  -Xlint:-options -encoding UTF-8 \
  -d "$OUT/classes" \
  @"$OUT/sources.txt"

echo "== d8: dex"
find "$OUT/classes" -name '*.class' > "$OUT/classes.txt"
"$JAVA_HOME/bin/java" -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 \
  --lib "$ANDROID_JAR" --min-api 10 \
  --output "$OUT/dex" @"$OUT/classes.txt"

echo "== package"
cp "$OUT/dex/classes.dex" "$OUT/"
( cd "$OUT" && "$BT/aapt" add -f app.unsigned.apk classes.dex >/dev/null )
"$BT/zipalign" -f 4 "$OUT/app.unsigned.apk" "$OUT/app.aligned.apk"

echo "== sign"
if [ ! -f "$KEYSTORE" ]; then
  mkdir -p "$(dirname "$KEYSTORE")"
  "$JAVA_HOME/bin/keytool" -genkeypair -v \
    -keystore "$KEYSTORE" -storetype PKCS12 \
    -storepass "$KEYPASS" -keypass "$KEYPASS" \
    -alias "$ALIAS" -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Photo Transfer, O=Photo Transfer, C=HR" >/dev/null 2>&1
  echo "   made a signing key at $KEYSTORE (keep it: a new one cannot upgrade an install)"
fi
"$BT/apksigner" sign \
  --ks "$KEYSTORE" --ks-pass "pass:$KEYPASS" --key-pass "pass:$KEYPASS" \
  --ks-key-alias "$ALIAS" \
  --min-sdk-version 10 \
  --v1-signing-enabled true --v2-signing-enabled false --v3-signing-enabled false \
  --out "$ROOT/dist/photo-transfer.apk" "$OUT/app.aligned.apk"

mkdir -p "$ROOT/dist"
echo
echo "built $(du -h "$ROOT/dist/photo-transfer.apk" | cut -f1)  ->  dist/photo-transfer.apk"
"$BT/apksigner" verify --print-certs "$ROOT/dist/photo-transfer.apk" | head -4
