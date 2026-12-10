# Releasing

The camera is a closed device that a stranger will install this on with a USB
cable — there is no store, no rollback and no server to fix a mistake. So a
release here is a small, boring, repeatable sequence, and the two things it must
get right are *the version* and *the signature*.

Nothing in this file is new work: every command is one of the tools, run in order.

## Once per machine

```bash
tools/setup-toolchain.sh     # JDK 17, build-tools, platforms;android-10
pip install pillow           # tools/make-fake-card.py draws the test card
tools/make-signing-key.sh    # the release key; never again

# apksigner is a wrapper that shells out to `java`, so it needs both on PATH
export JAVA_HOME=$HOME/toolchains/jdk17
export PATH="$JAVA_HOME/bin:$HOME/Android/Sdk/build-tools/30.0.3:$PATH"
```

Then `tools/local.conf` (gitignored) names that key so builds cannot pick the
wrong one:

```bash
RELEASE_KEYSTORE=.keys/photo-transfer-release.keystore
RELEASE_KEYSTORE_PASSWORD='…'      # optional: without it, each build asks
RELEASE_CERT_SHA256=82:5D:D1:…     # the digest make-signing-key.sh printed
```

The `RELEASE_` prefix is not decoration: a sourced file that assigns the same
name the environment uses silently overrides the caller, so `ANDROID_KEYSTORE=…
tools/build-apk.sh` would be ignored. Local settings live under `RELEASE_*`, the
environment names stay `ANDROID_*` / `EXPECTED_CERT_SHA256`, and the environment
wins.

That last line is the positive check: `tools/build-apk.sh` compares the
certificate it just signed with against it, and on a mismatch **deletes the APK**
and fails, rather than leaving a wrongly-signed artifact in `dist/` for somebody
to publish. Do not rely on remembering a digest — this is the guard that makes
"built with the disposable key" impossible to publish by accident.

Back `.keys/photo-transfer-release.keystore` up somewhere that is not this
laptop. It is the only file here whose loss costs somebody an uninstall.

## The checklist

### 1. Bump the version, in three places

```bash
VERSION=0.1.1
CODE=2       # versionCode: a counter, never reused, never decreased
```

| where | what |
|---|---|
| `android/AndroidManifest.xml` | `android:versionName="$VERSION"` **and** `android:versionCode="$CODE"` |
| `core/src/phototransfer/Router.java` | `VERSION = "$VERSION"` — this is what `/api/info` and the page report |

`tools/build-apk.sh` refuses to build when the manifest and `Router.VERSION`
disagree, which is the mistake that actually happens. `versionCode` is what
Android compares to decide that a new APK may replace an installed one, so it
must go up every time — even for a rebuild of the same version.

### 2. Prove it still works

```bash
tools/build-host.sh
tools/check.sh                  # 33 assertions across the protocol
node --test tools/test-web.mjs  # the pure half of the page
shellcheck -S warning tools/*.sh
```

`check.sh` builds nothing the camera runs differently, so if the APK is going out
it is also worth one honest pass on the body — `tools/camera.sh deploy` installs,
restarts and photographs the LCD in one go.

If the UI changed, regenerate the screenshots so the docs match the release:

```bash
tools/run-host.sh --card cards/dev &
node tools/screens.mjs
```

### 3. Build and check the artifact

```bash
tools/build-apk.sh
apksigner verify --print-certs dist/photo-transfer.apk
sha256sum dist/photo-transfer.apk
```

Expected: `Verifies`, v1 scheme `true`, v2/v3 `false` (the camera's Android 2.3.7
does not know them), and the certificate digest equal to the one
`tools/make-signing-key.sh` printed. If the digest is
`0d4bfc84…` you have built with the disposable development key — that APK can
never replace an installed one, so stop and fix `local.conf`.

### 4. Commit and tag

```bash
git add -A
git commit -m "Photo Transfer $VERSION: <one line about what changed>"
git tag -s "v$VERSION" -m "Photo Transfer $VERSION"
git tag -v "v$VERSION"          # must say "Good signature"
git push origin main --tags
```

Signed tags matter more than signed commits here: the tag is the claim that *this
exact APK* is the release, and a stranger can check it with a public key rather
than trust in a download.

### 5. Publish

Attach to the GitHub release:

* `photo-transfer.apk` — the file from step 3, renamed without the version so
  the download URL stays stable, and **the same bytes** you checksummed;
* the SHA-256 of the file;
* the signing certificate SHA-256 (the digest above);
* the verified-on line: model, firmware, e.g. `ILCE-6000, fw 3.21`;
* what is still broken, honestly — video playback and multi-select download are
  the current two, and a limitation nobody reads in the README is one they will
  report as a bug.

Release notes should say how to install, in the order that works:
`MENU → Setup → USB Connection → Mass Storage`, then Sony-PMCA-RE, then
`MENU → Application → Application List → Photo Transfer`.

### 6. Verify like a stranger would

```bash
sha256sum photo-transfer.apk                    # matches the release notes
apksigner verify --print-certs photo-transfer.apk | grep SHA-256
```

And say so in the notes: these two commands are the whole trust story, because
the app has no store review, no update channel and no telemetry.

## Things that are deliberate, not oversights

* **v1 (JAR) signing only.** v2/v3 are disabled on purpose; an APK that carries
  only them is rejected by the camera's Android 2.3.7.
* **The keystore is in the repository folder.** `.keys/` is `700` and gitignored.
  It is an identity, not a password: a fork must make its own with
  `tools/make-signing-key.sh`, otherwise its builds would install *over* yours.
* **No automatic release.** A workflow can build and attach an artifact, but a
  release is a decision about other people's cameras; it stays manual.

## If a release is wrong

Nothing is encrypted with the key, so a bad release is fixed by shipping a higher
`versionCode` — an installed app can always be replaced by a newer one signed
with the same key, and never downgraded. For a camera that is already broken,
the escape hatch is to uninstall it from *Application List* (or
`adb shell pm uninstall phototransfer.app`) and install a good build.

That is the reason step 2 exists: the recovery is a USB cable and a manual
uninstall, which is a poor thing to ask of a stranger.
