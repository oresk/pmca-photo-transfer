# Working on this

Three commands cover the loop, and they all run on a laptop — no camera needed.

```bash
tools/setup-toolchain.sh     # JDK 17, Android build-tools, platform android-10
tools/dev.sh                 # fake card, build, serve on :8080
tools/check.sh               # 44 assertions across the protocol
```

`dev.sh` generates a synthetic card with `tools/make-fake-card.py`, which needs
`python3-pillow` and `exiftool` — the Exif thumbnails it writes are the thing the
app reads, so a card without them tests nothing.

## The rules that are not negotiable

**`core/` is compiled against `platforms/android-10/android.jar`**, the camera's own
API level, by both builds. That means `java.nio.file`, `java.util.stream` and
anything else newer than Android 2.3.7 is a compile error here rather than a crash
on somebody's camera. Do not "fix" a compile error by moving the code to `host/`.

**Language level is 8, but the syntax is written by hand as Java 6**: no diamonds, no
lambdas, no try-with-resources, no switch on `String`. The camera's runtime is old
and `core/` is also dexed for it.

**`web/` is served raw.** No build step, no framework, ES5 only, because the camera
serves those files out of its own APK to whatever browser the phone happens to have.

**`web/app.js` stays one file.** Splitting the grid and the viewer into modules would
read better and cost a round trip each: ~1 MB/s link, ~450 ms latency, assets served
no-cache, and the page cannot paint until the last one arrives. Only pure logic lives
apart (`web/core.js`), because that is the part with tests.

**Every Wi-Fi call runs on the `WifiAgent` thread.** A synchronous binder call that
stops answering while the radio is switching will freeze the panel if it is made from
the UI thread, and the only way out of that is the battery.

## Tests

| | |
|---|---|
| `tools/check.sh` | starts the simulator and asserts the protocol: endpoints, ranges, refusals, previews, the log |
| `node --test tools/test-web.mjs` | the pure half of the page — grouping, shapes, dates — no browser |
| `shellcheck -S warning tools/*.sh` | the scripts |

CI runs all three on every push, and builds the APK.

## On a real camera

Read [docs/camera.md](docs/camera.md) first; it is the accumulated record of what this
body does when you ask it something. The two things that will cost you an afternoon
if you skip them:

* **`tools/camera.sh kill` before `tools/camera.sh deploy`.** Installing over a
  running copy leaves the panel black and unresponsive, and `am start` of our own app
  exits 0 while refusing to start it.
* **The card's FUSE layer takes DOS 8.3 names only.** Anything longer fails with
  `ENOENT`, silently, from the app's point of view.

## Releasing

[docs/release.md](docs/release.md) is the checklist. The version is written once, in
`android/AndroidManifest.xml`; `tools/version.sh` generates the Java class the server
reports it from, so there is no second place to forget.

## Licence

MIT. By contributing you agree to licence your work the same way.
