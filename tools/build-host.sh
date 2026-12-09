#!/usr/bin/env bash
# Compile the camera's transfer code and the host simulator with a plain JDK.
#
# The core is compiled with --release 8 on purpose: it must stay inside the API
# surface an Android 2.3.7 camera has, and --release 8 refuses anything newer.
# (Language level is still 8, so Java 7+ syntax has to be avoided by hand: no
# diamonds, no lambdas, no try-with-resources, no switch on String.)
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
JAVA_HOME=${JAVA_HOME:-$HOME/toolchains/jdk17}
OUT="$ROOT/out/host"

if [ ! -x "$JAVA_HOME/bin/javac" ]; then
  echo "no JDK at $JAVA_HOME — run tools/setup-toolchain.sh" >&2
  exit 1
fi

rm -rf "$OUT"
mkdir -p "$OUT/classes"

find "$ROOT/core/src" "$ROOT/host/src" -name '*.java' | sort > "$OUT/sources.txt"

"$JAVA_HOME/bin/javac" \
  --release 8 \
  -Xlint:-options \
  -encoding UTF-8 \
  -d "$OUT/classes" \
  @"$OUT/sources.txt"

echo "built $(wc -l < "$OUT/sources.txt") sources -> out/host/classes"
