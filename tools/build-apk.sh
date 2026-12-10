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

# per-machine values -- the keystore *path*, never its password. tools/local.conf
# is gitignored (copy tools/local.conf.example), so one developer's release key
# is the default for their builds without ever being named in the repository.
if [ -f "$ROOT/tools/local.conf" ]; then
  # shellcheck disable=SC1091
  . "$ROOT/tools/local.conf"
fi

JAVA_HOME=${JAVA_HOME:-$HOME/toolchains/jdk17}
SDK=${ANDROID_SDK:-${ANDROID_HOME:-$HOME/Android/Sdk}}
BT="$SDK/build-tools/30.0.3"
PLATFORM=${ANDROID_PLATFORM:-android-10}
ANDROID_JAR="$SDK/platforms/$PLATFORM/android.jar"

OUT="$ROOT/out/apk"
# Where the signing key lives, and which password opens it. Neither is in the
# repository: a release key is a long-lived secret (it is the only thing that
# lets a new APK replace an installed one), so it is passed in — from the
# environment, or typed when the key is there and the environment is empty.
#
#   ANDROID_KEYSTORE=/path/to/photo-transfer-release.keystore
#   ANDROID_KEYSTORE_PASSWORD=...   (or you will be prompted)
#   ANDROID_KEY_ALIAS=phototransfer
# local.conf says RELEASE_KEYSTORE and not ANDROID_KEYSTORE on purpose: sourcing
# a file that assigns the same name the environment uses would silently override
# the caller, so the file gets its own name and the environment wins.
ANDROID_KEYSTORE=${ANDROID_KEYSTORE:-${RELEASE_KEYSTORE:-}}

# an explicitly named keystore is never created: a typo would otherwise mint a
# new key and sign a release that can never replace an install
KEYSTORE_EXPLICIT=0
[ -n "${ANDROID_KEYSTORE:-}" ] && KEYSTORE_EXPLICIT=1
# a relative path is relative to the repository root, so local.conf can say
# `.keys/photo-transfer-release.keystore` instead of hardcoding a home directory
case "${ANDROID_KEYSTORE:-}" in
  "" | /*) ;;
  *) ANDROID_KEYSTORE="$ROOT/$ANDROID_KEYSTORE" ;;
esac

KEYSTORE=${ANDROID_KEYSTORE:-$ROOT/.keys/photo-transfer.keystore}
ALIAS=${ANDROID_KEY_ALIAS:-phototransfer}
KEYPASS=${ANDROID_KEYSTORE_PASSWORD:-}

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

# The version is written down twice -- the manifest (what Android compares to
# decide "is this an upgrade") and Router.VERSION (what /api/info and therefore
# the page report). A release where they disagree ships an app that says 0.1.0
# on the phone and 0.1.1 in the store, so refuse to build one.
MANIFEST_VERSION=$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' "$ROOT/android/AndroidManifest.xml")
CORE_VERSION=$(sed -n 's/.*VERSION = "\([^"]*\)".*/\1/p' "$ROOT/core/src/phototransfer/Router.java")
if [ -n "$MANIFEST_VERSION" ] && [ "$MANIFEST_VERSION" != "$CORE_VERSION" ]; then
  echo "version mismatch: AndroidManifest versionName=$MANIFEST_VERSION," >&2
  echo "Router.VERSION=$CORE_VERSION. Bump both, and versionCode too." >&2
  exit 1
fi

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
if [ ! -f "$KEYSTORE" ] && [ "$KEYSTORE_EXPLICIT" = 1 ]; then
  echo "ANDROID_KEYSTORE names $KEYSTORE, which does not exist." >&2
  echo "Refusing to create one there: a new key cannot upgrade an install." >&2
  echo "If you meant to make a release key, run tools/make-signing-key.sh." >&2
  exit 1
fi

if [ ! -f "$KEYSTORE" ]; then
  # No key at all and nobody named one: this is a development build for a camera
  # you own, so make a disposable one.
  # For anything you publish, run tools/make-signing-key.sh once instead and
  # keep that key backed up.
  mkdir -p "$(dirname "$KEYSTORE")"
  if [ -z "$KEYPASS" ]; then
    if [ ! -t 0 ]; then
      echo "no keystore at $KEYSTORE and no ANDROID_KEYSTORE_PASSWORD: cannot" >&2
      echo "create one without a password to protect it." >&2
      exit 1
    fi
    printf 'new keystore password: '; read -rs KEYPASS; printf '\n'
  fi
  export KEYPASS
  "$JAVA_HOME/bin/keytool" -genkeypair -v \
    -keystore "$KEYSTORE" -storetype PKCS12 \
    -storepass:env KEYPASS -keypass:env KEYPASS \
    -alias "$ALIAS" -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Photo Transfer, O=Photo Transfer, C=HR" >/dev/null 2>&1
  echo "   made a development signing key at $KEYSTORE"
  echo "   (keep it: a new one cannot upgrade an install)"
elif [ -z "$KEYPASS" ]; then
  if [ -t 0 ]; then
    printf 'keystore password for %s: ' "$(basename "$KEYSTORE")"; read -rs KEYPASS; printf '\n'
  else
    echo "no ANDROID_KEYSTORE_PASSWORD and no terminal to prompt: cannot sign" >&2
    exit 1
  fi
fi
# env: rather than pass:, so the password is not in this process's argv where
# any other local user can read it out of `ps`
export KEYPASS
"$BT/apksigner" sign \
  --ks "$KEYSTORE" --ks-pass env:KEYPASS --key-pass env:KEYPASS \
  --ks-key-alias "$ALIAS" \
  --min-sdk-version 10 \
  --v1-signing-enabled true --v2-signing-enabled false --v3-signing-enabled false \
  --out "$ROOT/dist/photo-transfer.apk" "$OUT/app.aligned.apk"

mkdir -p "$ROOT/dist"
echo
echo "built $(du -h "$ROOT/dist/photo-transfer.apk" | cut -f1)  ->  dist/photo-transfer.apk"
"$BT/apksigner" verify --print-certs "$ROOT/dist/photo-transfer.apk" | head -4
