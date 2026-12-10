#!/usr/bin/env bash
# Compile the camera's transfer code and the host simulator with a plain JDK.
#
# core/ is compiled against platforms/android-10/android.jar — the camera's own
# API level, the same jar tools/build-apk.sh uses — so the dev loop refuses
# anything the camera cannot run: no java.nio.file, no java.util.stream, no API
# added after Android 2.3.7. Compiling core/ against the desktop JDK instead
# (what `--release 8` alone does) lets all of that through and only the APK
# build notices, i.e. at the worst possible moment.
#
# host/ is ordinary desktop Java and is compiled with --release 8 against core's
# output. Language level is still 8, so Java 7+ syntax is avoided by hand: no
# diamonds, no lambdas, no try-with-resources, no switch on String.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
JAVA_HOME=${JAVA_HOME:-$HOME/toolchains/jdk17}
SDK=${ANDROID_SDK:-${ANDROID_HOME:-$HOME/Android/Sdk}}
OUT="$ROOT/out/host"

if [ ! -x "$JAVA_HOME/bin/javac" ]; then
  echo "no JDK at $JAVA_HOME — run tools/setup-toolchain.sh" >&2
  exit 1
fi

# API 10 by default; a machine that only has a newer platform still builds, it
# just stops policing the API surface, which is said out loud below.
ANDROID_JAR=""
for p in "$SDK/platforms/android-10/android.jar" "$SDK"/platforms/android-*/android.jar; do
  [ -f "$p" ] && { ANDROID_JAR="$p"; break; }
done

rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/gen/phototransfer"

# the version lives in the manifest; this is the one generated source in the tree
"$ROOT/tools/version.sh" > "$OUT/gen/phototransfer/Version.java"

find "$ROOT/core/src" -name '*.java' | sort > "$OUT/core.txt"
echo "$OUT/gen/phototransfer/Version.java" >> "$OUT/core.txt"
find "$ROOT/host/src" -name '*.java' | sort > "$OUT/host.txt"

echo "== core: $(wc -l < "$OUT/core.txt") sources"
if [ -n "$ANDROID_JAR" ]; then
  echo "   against $(basename "$(dirname "$ANDROID_JAR")")/android.jar"
  "$JAVA_HOME/bin/javac" \
    -source 8 -target 8 -bootclasspath "$ANDROID_JAR" \
    -Xlint:-options \
    -encoding UTF-8 \
    -d "$OUT/classes" \
    @"$OUT/core.txt"
else
  echo "   no android.jar under $SDK/platforms — compiling with --release 8." >&2
  echo "   API drift will NOT be caught here, only in tools/build-apk.sh." >&2
  echo "   Run tools/setup-toolchain.sh to install platforms;android-10." >&2
  "$JAVA_HOME/bin/javac" \
    --release 8 \
    -Xlint:-options \
    -encoding UTF-8 \
    -d "$OUT/classes" \
    @"$OUT/core.txt"
fi

echo "== host: $(wc -l < "$OUT/host.txt") sources"
"$JAVA_HOME/bin/javac" \
  --release 8 \
  -Xlint:-options \
  -encoding UTF-8 \
  -cp "$OUT/classes" \
  -d "$OUT/classes" \
  @"$OUT/host.txt"

echo "built $(( $(wc -l < "$OUT/core.txt") + $(wc -l < "$OUT/host.txt") )) sources -> out/host/classes"
