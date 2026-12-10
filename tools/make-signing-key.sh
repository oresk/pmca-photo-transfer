#!/usr/bin/env bash
# Make the key that signs a *release* APK. Run it once per project, keep the
# result forever, and never commit it.
#
#   tools/make-signing-key.sh                                  # prompts
#   ANDROID_KEYSTORE_PASSWORD=... tools/make-signing-key.sh    # non-interactive (CI, or a wrapper)
#
# Why this is not just "let build-apk.sh generate one": the certificate is the
# only thing that lets a new APK replace an installed one. Lose the key and every
# camera that already has the app must be uninstalled by hand before it can take
# the next build. So the release key is made deliberately, on its own, and backed
# up — and build-apk.sh only ever auto-generates a disposable development key.
#
# The output is a PKCS12 keystore, which is what apksigner wants and what
# keytool has understood since Java 9. Android's v1 signing scheme does not care
# about the key size beyond RSA 2048, but a longer-lived, larger key costs nothing
# here: the camera never validates a certificate chain, it only compares digests.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
JAVA_HOME=${JAVA_HOME:-$HOME/toolchains/jdk17}

# Same directory and naming as tools/build-apk.sh: one canonical place for keys,
# inside the checkout and gitignored, so the key this writes is the key that
# build looks for. -dev.keystore is the disposable one build-apk.sh mints for a
# camera on your desk; this script makes the one that signs releases.
KEYSTORE=${ANDROID_KEYSTORE:-$ROOT/.keys/photo-transfer-release.keystore}
ALIAS=${ANDROID_KEY_ALIAS:-phototransfer}
# 10 000 days: the key must outlive the app, and an expired certificate cannot
# sign a replacement.
DAYS=${ANDROID_KEY_VALIDITY_DAYS:-10000}

KEYTOOL="$JAVA_HOME/bin/keytool"
if [ ! -x "$KEYTOOL" ]; then
  echo "no keytool at $KEYTOOL — run tools/setup-toolchain.sh" >&2
  exit 1
fi

if [ -f "$KEYSTORE" ]; then
  echo "refusing to touch $KEYSTORE: it already exists." >&2
  echo "A new key cannot replace an install signed with this one; keep using it." >&2
  echo "   inspect it:  keytool -list -v -keystore $KEYSTORE -storetype PKCS12" >&2
  exit 1
fi

if [ -z "${ANDROID_KEYSTORE_PASSWORD:-}" ]; then
  if [ ! -t 0 ]; then
    echo "no ANDROID_KEYSTORE_PASSWORD and no terminal to prompt on" >&2
    exit 1
  fi
  # Typed twice, never echoed, never in argv or shell history.
  printf 'new keystore password: '
  read -rs ANDROID_KEYSTORE_PASSWORD
  printf '\nagain: '
  read -rs again
  printf '\n'
  if [ "${ANDROID_KEYSTORE_PASSWORD}" != "$again" ]; then
    echo "they do not match; nothing written." >&2
    exit 1
  fi
  unset again
  if [ "${#ANDROID_KEYSTORE_PASSWORD}" -lt 12 ]; then
    echo "use at least 12 characters: this password is the only thing between" >&2
    echo "a copied keystore and a forged update." >&2
    exit 1
  fi
fi

umask 077
mkdir -p "$(dirname "$KEYSTORE")"

# the password goes through the environment, not argv, so it does not show up in
# `ps` for the second and a half this takes
export KEYPASS="$ANDROID_KEYSTORE_PASSWORD"
export ANDROID_KEYSTORE_PASSWORD

"$KEYTOOL" -genkeypair \
  -keystore "$KEYSTORE" -storetype PKCS12 \
  -storepass:env KEYPASS -keypass:env KEYPASS \
  -alias "$ALIAS" -keyalg RSA -keysize 4096 -validity "$DAYS" \
  -dname "CN=Photo Transfer, O=Photo Transfer, C=HR"

unset KEYPASS

chmod 600 "$KEYSTORE"
DIGEST=$("$KEYTOOL" -list -v -keystore "$KEYSTORE" -storetype PKCS12 \
  -storepass:env ANDROID_KEYSTORE_PASSWORD 2>/dev/null \
  | sed -n 's/^[[:space:]]*SHA256: //p' | head -1)

cat <<EOF

made $KEYSTORE
  alias  $ALIAS
  sha256 $DIGEST

Now, in this order:

 1. Put the password in your password manager under "Photo Transfer APK signing".
 2. Back the file up somewhere that is not this laptop, twice.
 3. Record the digest above in the release notes: it is how somebody verifies
    that a downloaded APK came from you
      apksigner verify --print-certs dist/photo-transfer.apk

Build a release with it -- either name it for this shell:

  ANDROID_KEYSTORE=.keys/photo-transfer-release.keystore tools/build-apk.sh

or, better, put both the path and the digest in tools/local.conf so every build
uses it and a build with any other key fails instead of publishing:

  RELEASE_KEYSTORE=.keys/photo-transfer-release.keystore
  EXPECTED_CERT_SHA256=$DIGEST

Not a secret, and safe to share: an APK's certificate contains only the CN/O/C
above and the public key.
EOF
