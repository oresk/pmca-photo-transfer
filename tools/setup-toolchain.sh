#!/usr/bin/env bash
# Everything needed to build both halves, installed without root.
#
#   JDK 17                     ~190 MB   host simulator + APK toolchain
#   Android build-tools 30.0.3  ~55 MB   aapt, d8, zipalign, apksigner
#   Android platform 28         ~60 MB   android.jar to compile against
#
# No NDK: nothing here is native. --release 8 keeps the core inside the API
# surface an Android 2.3.7 camera has.
set -euo pipefail

JDK_DIR=${JDK_DIR:-$HOME/toolchains/jdk17}
SDK=${ANDROID_SDK:-$HOME/Android/Sdk}

if [ -x "$JDK_DIR/bin/javac" ]; then
  echo "== jdk: $("$JDK_DIR/bin/java" -version 2>&1 | head -1)"
else
  echo "== jdk: downloading Temurin 17 into $JDK_DIR"
  tmp=$(mktemp -d)
  curl -sL -o "$tmp/jdk.tar.gz" "https://api.adoptium.net/v3/binary/latest/17/ga/linux/x64/jdk/hotspot/normal/eclipse"
  mkdir -p "$JDK_DIR"
  tar xzf "$tmp/jdk.tar.gz" -C "$JDK_DIR" --strip-components=1
  rm -rf "$tmp"
  echo "   $("$JDK_DIR/bin/java" -version 2>&1 | head -1)"
fi

export JAVA_HOME="$JDK_DIR"
export PATH="$JAVA_HOME/bin:$PATH"

if [ -x "$SDK/build-tools/30.0.3/aapt" ] && [ -f "$SDK/platforms/android-28/android.jar" ]; then
  echo "== sdk: already at $SDK"
else
  echo "== sdk: downloading command line tools into $SDK"
  tmp=$(mktemp -d)
  curl -sL -o "$tmp/cmdline.zip" "https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip"
  unzip -q "$tmp/cmdline.zip" -d "$tmp/ct"
  mkdir -p "$SDK/cmdline-tools"
  rm -rf "$SDK/cmdline-tools/latest"
  mv "$tmp/ct/cmdline-tools" "$SDK/cmdline-tools/latest"
  yes | "$SDK/cmdline-tools/latest/bin/sdkmanager" --licenses >/dev/null 2>&1 || true
  "$SDK/cmdline-tools/latest/bin/sdkmanager" "build-tools;30.0.3" "platforms;android-28"
  rm -rf "$tmp"
fi

cat <<EOF

toolchain ready
  JAVA_HOME=$JAVA_HOME
  ANDROID_SDK=$SDK

put these in your shell, or just call the tools/ scripts (they default to the
same paths):

  export JAVA_HOME=$JAVA_HOME
  export ANDROID_SDK=$SDK
EOF
