# Running it on the camera

Target: ILCE-6000 (α6000), firmware 3.21 — but nothing here is model specific.
Any body with `MENU → Application` should take it (the whole PlayMemories
generation: a5000/a5100/a6000/a6300/a6500, a7/a7 II/a7R/a7R II/a7S II, RX100 III–V,
RX10 II/III, NEX-5R/5T/6, HX60/90, …).

**It runs on a real α6000.** Wi-Fi Direct comes up, the phone joins by scanning
the code, and the page serves a real 260-file RAW+JPEG card. What that first
session on the body taught us is in [What the camera actually said](#what-the-camera-actually-said),
and the checklist below is what to re-check after every change.

## The icon in the Application List

Measured from Sony's own launcher (`/system/app/ScalarALauncher.apk`), not guessed:
each tile is 208 x 175 px, with a 68 px label area and an **icon ImageView of
72 x 96 px**, `scaleType=FIT_CENTER`.

72 x 96 is not a typo: on this panel that is 7.47 x 7.48 mm, square on the glass —
the same 4/3 compensation as everything else here. Sony's own apps ship exactly that
size, in `drawable-nodpi` so no density scaling touches them:

| app | icon |
|---|---|
| Application Management | `s_16_dd_parts_app_icon_manager.png`, 72 x 96, nodpi |
| PlayMemories Camera Apps | `s_16_dd_parts_app_icon_market.png`, 72 x 96, nodpi |
| this app | `res/drawable-nodpi/icon.png`, 72 x 96 |

A square icon is the wrong shape twice over: `FIT_CENTER` fits it to 72 px wide and
leaves 12 px of the slot empty top and bottom, and drawn square the glass stretches
it 4/3 wide. This app shipped exactly that (a 96 x 96 PNG in the mdpi bucket) until
the layout above was read.

The artwork is drawn in `tools/icon/icon.svg` in a square 96x96 coordinate system
and squashed to 72x96 by `tools/icon.sh` — so a circle in the SVG is a round circle
on the glass, and the icon reads level next to the built-in apps. Third-party apps
that ship a square icon, Recipe Lab for one, render 72x72 and look squat as a
result: `FIT_CENTER` leaves a quarter of the slot empty.

The two-line labels are literal newlines in the manifest's label —
`'PlayMemories\nCamera Apps'` — not wrapping. Ours is one line, and fits.

## Install

1. `tools/build-apk.sh` → `dist/photo-transfer.apk`
2. On the camera: `MENU → Setup → USB Connection → Mass Storage`, then plug in.
3. On the computer, [Sony-PMCA-RE](https://github.com/ma1co/Sony-PMCA-RE):
   * GUI: `pmca-gui.exe` → *Install app* → *Select an apk* → `dist/photo-transfer.apk` → *Install selected app*
   * CLI: `pmca-console install -f dist/photo-transfer.apk`
4. The camera flickers and switches modes on its own for about a minute. Go by
   the computer's `Task completed successfully`, not by the camera's screen.
5. Unplug, power-cycle, then `MENU → Application → Application List → Photo Transfer`.

The APK is signed with `.keys/photo-transfer-dev.keystore`, created on the first
build with whatever password you type for it. It is disposable, but **keep it
anyway**: an install signed with another key cannot replace this one — the app
would have to be removed first. For a build you hand to other people, make a real
key instead: see [Signing and releasing](#signing-and-releasing) below.

> **Upgrading from an early build:** those were installed as `camweb.app` under a
> different signer. Uninstall that one from *Application List* first; Android
> treats the two as unrelated apps, so leaving it installed just gives you two
> icons and two servers competing for port 8080.

## Signing and releasing

Android's rule is simple and unforgiving: an update installs over an app only if
the certificate digest matches. So the signing key outlives every build, and
losing it means every camera that has the app must be uninstalled by hand before
it can take the next one. Two keys exist in practice:

| | development | release |
|---|---|---|
| made by | `tools/build-apk.sh`, on first build | `tools/make-signing-key.sh`, once, on purpose |
| where | `.keys/photo-transfer-dev.keystore` | `.keys/photo-transfer-release.keystore` |
| password | whatever you typed on first build | yours, in a password manager |
| for | a camera on your desk | an APK other people install |

```bash
tools/make-signing-key.sh            # prompts twice, writes nothing until both match

# once, in tools/local.conf (gitignored): only the path, never the password
RELEASE_KEYSTORE=.keys/photo-transfer-release.keystore

tools/build-apk.sh                   # asks for the password
apksigner verify --print-certs dist/photo-transfer.apk
```

`build-apk.sh` sources `tools/local.conf`, so after that line the release key is
what every build uses — no environment variable to forget, and no way to publish
something signed with the disposable key by accident. A path named explicitly in
the environment or in `local.conf` is never created: a typo there would otherwise
mint a new key, and a build signed with it can never replace an install.

Add `RELEASE_KEYSTORE_PASSWORD=…` to the same file and builds are unattended
(the `RELEASE_` names exist so that `ANDROID_KEYSTORE_PASSWORD=… tools/build-apk.sh`
on a command line still wins over the file).
That is a plaintext password in a file that is only as safe as the account it
belongs to (`600`, gitignored) — fine for one person's laptop, not something to
copy into a shared machine. Leaving it out costs one prompt per build.

`make-signing-key.sh` refuses to overwrite an existing keystore, refuses a
password under 12 characters, writes the file `600`, keeps the password out of
`ps`, and prints the certificate's SHA-256 digest for the release notes. Builds
take the password from `ANDROID_KEYSTORE_PASSWORD`, or prompt on a terminal when
it is unset, so it never has to be written into the repository or a shell history
file.

The digest is what a downloader can check:

```
Signer #1 certificate SHA-256 digest: 0d4bfc84…
```

Only v1 (JAR) signing is enabled, deliberately: the camera's Android 2.3.7 does
not know v2 or v3 signatures, and would reject an APK that carries only those.

The whole publish sequence — version bump, checks, signed tag, what to attach —
is in [release.md](release.md).

If the key is lost, nothing is broken — nothing is encrypted with it — but the
next build is a *different* app as far as Android is concerned:

```bash
adb shell pm uninstall phototransfer.app     # or Application List on the camera
```

## What it does when opened

1. keeps the screen on, tells the camera framework it is in front
   (`com.android.server.DAConnectionManagerService.AppInfoReceive`)
2. asks for auto-power-off to stay off (`…DAConnectionManagerService.apo`,
   `apo_info=APO/NO`)
3. starts the HTTP server on 8080
4. brings up whichever network mode it is in (see below)
5. draws the codes: **1 · JOIN** (`WIFI:T:WPA;S:…;P:…;;`) and **2 · OPEN**
   (`http://<address>:8080/`)

Leaving the app (`MENU`, trash/back, or the camera's playback button) reverses
all of it: server down, radio down, auto-power-off back on, screen keep-alive
cleared.

### Keys — as measured on an ILCE-6000

These are read off `PHOTOXFR/LOG.TXT`, not from documentation: everything except
the four-way, centre and MENU arrives with **keyCode 0**, so the scan code is the
only thing worth switching on.

| control | keyCode | scan | does |
|---|---|---|---|
| **MENU** | 82 | 514 | leave (stops the server, lowers the radio, restores auto-power-off) |
| trash | 0 | 595 | leave |
| **centre** | 23 | 232 | answer the mode question, retry a network search that found nothing, or choose in the network list |
| **wheel** | 0 | **528 / 529** | show the other QR code |
| **Fn** | 0 | 520 | ask to switch `hotspot ⇄ network` — centre confirms, Fn again cancels |
| **MENU** (again) | 82 | 514 | cancel the "leave?" question |
| four-way | 21 / 22 | 105 / 106 | show the other QR code |
| **AEL** | 0 | **532** | show / hide the debug panel |
| playback | 0 | 207 | swallowed (serving continues) |
| shutter | 0 | 516 / 518 | ignored |

The α6000's wheel is **528/529**, not the 522/523 that other bodies in the same
family report — which is exactly why guessing the mapping is a bad idea. Any key
that is not in the table still steps to the other code, and the footer prints
`key <code> scan <code>` for the last press, so a new body can be mapped by
pressing things and reading the screen.

### Captive portal ("sign in to network")

Joining the camera's hotspot can behave like joining a hotel network: the phone
opens *our* page instead of complaining about the internet.

Two halves, and they are in different states:

| half | what it does | state |
|---|---|---|
| HTTP | any request whose `Host` is a *name* (a connectivity check, or a page the user hoped to load) gets `302` to the gallery; requests to our IP are untouched | **works**, verified with `curl -H "Host: connectivitycheck.gstatic.com"` |
| DNS | every name resolves to the camera, so the phone's probe actually reaches us | **works where port 53 can be bound** — verified end to end with `dig @127.0.0.1 -p 5354 anything.example` → `192.168.122.1` |

The open question is only the port: an ordinary Android app cannot bind below
1024, so on the body it will most likely log
`captive dns: not available on port 53 (java.net.BindException: Permission denied)`
and the feature stays off, which costs nothing but a log line.

### Choosing a network (network mode)

The choice is made from what is actually in the air, not from a list of
everything the camera remembers:

| known networks visible | what happens |
|---|---|
| exactly one | joins it, no question |
| more than one | a list on the LCD: up/down to move, **centre** to join, **MENU** to give up and go back to hotspot |
| none | says so, and names what *is* around |

"Known" is `getConfiguredNetworks()` intersected with `getScanResults()`, logged
as `known and visible: wifi(-42)`. Only once a network is confirmed present is it
joined with `enableNetwork(id, true)` — the `true` disables the others, which is
safe then and was the bug the first time round: the camera had three saved
networks all at priority 0, the first one (`Fancy`) was out of range, and the
supplicant was left with nothing.

### What survives a restart

Two things are remembered in the app's own preferences (not on the card):

* **the mode** — the app reopens in `hotspot` or `network`, whichever you left it in;
* **the hotspot's name and key**.

That second one is worth explaining: the camera's Direct network is **not**
generated per session — the SSID and pre-shared key live in the camera's settings,
and the group-owner address is always `192.168.122.1`. So on the second run both
QR codes are drawn *before the radio starts*, and the status line says
`starting the camera's Wi-Fi… (as last time)`. When the group comes up the values
are compared and only redrawn if they differ. Encoding a 33×33 code takes
microseconds; the delay that made the first paint look broken was the wait for
Sony's Direct broadcast, not the QR.

In `network` mode the address is not known until DHCP, so the code says
`waiting for an address` and appears as soon as there is one.

### The last mode is remembered on the card

An update wipes the app's private data, so a preference is not enough to
remember whether the camera was left in hotspot or network mode — after every
install it came back on hotspot, and the first thing anybody did was switch it
back. The mode is written to `PHOTOXFR/MODE.TXT` (`network` or `hotspot`) as
well, read at startup with the preference as fallback, and written off the UI
thread. Verified the brutal way: `pm clear phototransfer.app`, start again, and
it comes up on the network it was last using.

### The panel's own screen

Three lines along the bottom: what it is doing now (`ready · scan the codes`),
which mode it is in (`NETWORK MODE`), and one dim line of hints ending in the
battery — labelled, because an unlabelled `68%` on a camera panel could be
anything. The debug panel's key is deliberately not advertised there; a camera
panel is not a place for a shortcut nobody asked for.

`AEL` toggles the spare half of the LCD — the gap under the address — which shows
what the app is doing. Two columns rather than padded spaces, because a
proportional font turns `REQUESTS   x` into a ragged column:

```
DEBUG · 8080 · fw 3.21        port and firmware never change, so they ride the heading
REQUESTS   142 · 3.4 MB sent  everything served since the app started
ACTIVE     2 of 12            requests being served right now
LAST       /api/thumb 8ms     the newest answer, and how long it took
CARD       262 files · 364 ms the last card walk (the FUSE layer is what is slow)
SERVER UP  00:42:07           this app's server, not the camera: it resets on relaunch
HEAP       4.6 / 24 MB        Dalvik used of max
```

`LAST` is the line to read when the page feels stuck: it says whether the phone is
still asking for anything, and what the camera answered. It drops the method and a
`200` because neither ever changes and both cost characters at 20 px. In hotspot mode the
status line above says *"a device joined the Wi-Fi"* when a phone connects, which
is the only place a client's arrival is announced.

`/__dev/debug?on=1` does the same over HTTP, which is how the screenshots in this
document were taken.

### Modes

| mode | what it does | which code is drawn |
|---|---|---|
| **hotspot** (default) | Sony's Wi-Fi Direct group owner, as the camera's own smartphone features do it: `setDirectEnabled(true)` → `startGo(last configuration)` → SSID and key come out of the group-created broadcast, address always `192.168.122.1` | both |
| **network** | no Direct at all: Wi-Fi station, joining whatever network the camera's `MENU → Wireless → Access Point Set.` already stores, then reporting the DHCP address it got | only **2 · OPEN** (there is no network to join) |

`Fn` asks before it switches: the panel shows *"Change to HOTSPOT MODE?"* with
`centre  change        Fn  keep NETWORK MODE`, and leaving asks *"Leave Photo
Transfer?"* with `centre  exit        MENU  stay` — the same key that asked the
question cancels it, so a mis-press costs one more press of the same button.
Nothing moves until the centre key
answers, because a mis-press while shooting would otherwise take the camera off
the network for a minute. In network mode a search that found nothing says so and
adds *"— centre to try again"*, which re-runs the whole search without leaving
the app. The last key press (key code and scan code) is shown in the footer, so
the mapping can be found on any body without guesswork.

Logs go to `PHOTOXFR/LOG.TXT` on the card (8.3 name, because the card's FUSE layer
takes nothing longer). It is readable over USB Mass Storage without any tools.

## What the camera actually said

First session, real card, firmware 3.21 — from `PHOTOXFR/LOG.TXT`:

```
listening on port 8080 (card /mnt/sdcard, 0 kB/s, 0 ms latency)
GET /api/info  200   161B  9048ms      <- the card walk, twice in parallel
GET /api/files 200 21223B  9623ms
GET /api/thumb 200 13373B   931ms      <- one second for a 13 KB thumbnail
GET /api/thumb 404    24B   208ms      <- real JPEGs my parser could not read
```

Four real bugs came out of that, all fixed:

| symptom | cause |
|---|---|
| `Cannot read the card` on the first load, thumbnails on the second | the walk took ~9 s, the page gave up at 8 s. The page now retries three times with backoff, allows 15/25 s, and the page's Rescan is what forces a fresh walk |
| thumbnails missing for real JPEGs | `findExif` required a start-of-frame marker within the first 4 KB, but Sony's Exif block is **~50 KB**, so the frame header is at ~52 KB and every real JPEG was rejected. Only the SOI marker is checked now |
| the walk cost 9 s | the listing opened **every** file to read its Exif orientation. Orientation now travels inside the preview/thumbnail as a 34-byte Exif APP1 segment, and the browser rotates it |
| ~1 s per thumbnail | the TIFF reader did four opens and a dozen seeks through the FUSE layer. It now does one open, one 256 KB read, and works from memory |

After the rewrite, measured on the body:

```
card walk: 260 files in 384ms          (was 9.6 s)
GET /api/thumb 200 6253B 266-631ms     (was ~931ms, then halved by a 64 KB window)
GET /api/preview 200 10059776B 6718ms  -> ~1.5 MB/s for a 10 MB JPEG
nfc: no adapter — the chip is not exposed to apps on this body
```

So: the walk was 25× too slow and is fixed; the thumbnails are still the slowest
thing in the system (each one opens the file and reads a 64 KB header window
through the FUSE layer), and that is where the next optimisation goes if the grid
still feels slow.

### NFC

Answered by the device itself rather than by guesswork: **`nfc: no adapter`**. The
α6000's NFC is Sony's own static tag, handled outside the Android subsystem, so an
app cannot rewrite it to point at this page. The QR code is the equivalent, and
it works on every phone rather than only the ones Sony's app supports.

## The checklist

Run these in order; each one tells you which layer broke.

| # | check | if it fails |
|---|---|---|
| 1 | app appears in `Application List` and opens without crashing | install again; check `PHOTOXFR/LOG.TXT` exists |
| 2 | status line goes from *starting…* to *ready — join this network* | the Direct broadcast never arrived. `LOG.TXT` will say `hotspot: …`. Try `MENU → Wireless → Airplane Mode → Off`, and `Wi-Fi → Single connection` |
| 3 | the LCD shows a network name and a password | `startGo` found no configuration, or `getPreSharedKey` returned null |
| 4 | the QR code appears and the phone camera offers to join | compare with `/__dev/qr?ssid=…&pass=…` on the host, which is verified to decode |
| 5 | the phone gets an IP on `192.168.122.1` and the page loads | `adb logcat -s phototransfer` (below); also try `curl` from a laptop joined to the same network |
| 6 | the grid fills with thumbnails | if the page loads but the grid is empty, the card walk is the problem: `PHOTOXFR/LOG.TXT` plus the `count` in `/api/info` |
| 7 | tapping a photo shows a preview | preview extraction on real Sony files — see below |
| 8 | *Original* downloads the RAW | `Range` handling; a 25 MB file should take ~25 s at the camera's speed |
| 9 | the camera does not sleep mid-transfer | the `APO/NO` broadcast; if it sleeps, the intent action or the extra name is wrong on this body |
| 9b | `Fn` / wheel switches to **network** mode and the camera joins the house Wi-Fi, showing its DHCP address | no stored network: set one with `MENU → Wireless → Access Point Set.` first. The log line `joined <ssid> as <ip> (gateway <gw>)` says what happened |
| 10 | leaving the app restores Wi-Fi, auto-power-off and the screen | same as 2 and 9, in reverse |

### The thumbnail is padded, not cropped

Sony prints the picture into a **fixed 4:3 thumbnail frame** instead of resizing
it: a 3:2 shot in the 160×120 IFD1 thumbnail gets 7 rows of pure black at the
top and at the bottom, a 16:9 shot would get 15, a 4:3 shot none. On a portrait
shot the Exif rotation turns those rows into columns, which is why the bars show
up along the **long** sides of the frame.

```bash
exiftool -b -ThumbnailImage cards/real/DCIM/100MSDCF/DSC06394.JPG > /tmp/t.jpg
identify /tmp/t.jpg                       # 160x120, although the picture is 3:2
python3 -c "from PIL import Image; g=Image.open('/tmp/t.jpg').convert('L'); \
  print([round(sum(g.getpixel((x,y)) for x in range(160))/160) for y in range(8)])"
# [2, 2, 1, 1, 2, 2, 2, 79]  <- seven black rows, then the picture
```

Nothing on the camera side needs to change: the server serves the IFD1 bytes
untouched, and the page measures the bars once per thumbnail (one 160×120 canvas
read), snaps the remaining shape to 3:2 / 4:3 / 16:9 within 2%, and shapes the
tile to that with `object-fit: cover`. A shape it cannot confirm falls back to
what the rest of the card measured.

### Real Sony files

The preview extractor was built against the documented `α6000` layout — the
1616×1080 preview in IFD0, the 160×120 thumbnail in IFD1 — and tested against
synthetic files in both variants (IFD0 and SubIFD). Real files may differ in
ways that matter:

```bash
# on the card, from a computer, before you debug on the camera:
exiftool -PreviewImageSize -ThumbnailImageSize DCIM/100MSDCF/DSC01234.ARW
exiftool -b -ThumbnailImage cards/…/DSC01234.ARW > t.jpg     # should be ~160×120
exiftool -b -PreviewImage  cards/…/DSC01234.ARW > p.jpg      # should be ~1616×1080
```

If `exiftool` finds them but the app does not, add the file to a `cards/` folder
and run `tools/run-host.sh --check` — it prints exactly what `Preview` extracted,
and dumps the bytes it read. That is the whole debugging loop, on the computer.

### Sharing needs internet, so the camera must not be the only network

A phone sends its traffic to whatever network it is joined to. On the camera's
own access point that means everything - including a photo handed to WhatsApp or
Signal - goes to a camera with no route to the internet, and the send fails.
There is no split DNS or per-destination routing to be had here: it is not a name
resolution problem, and neither iOS nor Android will route one app's uploads over
cellular just because Wi-Fi has no internet. (The only mechanism that does that
is a VPN/Network Extension app on the phone, which is a lot of machinery to
avoid a settings change.)

Two arrangements keep the phone online while it talks to the camera:

| how | who has internet | when |
|---|---|---|
| **camera joins the home Wi-Fi** (`Fn` → network mode) | everyone, phone included | at home; the best case, and what the LCD shows as `NETWORK` |
| **camera joins the phone's hotspot** | phone keeps its cellular data, camera is a client on the hotspot | travelling; this is the one to use in the field |

For the second: turn on the phone's personal hotspot, then on the camera
`MENU → Wireless → Access Point Set.` → add the phone's hotspot name and password,
then `Fn` → choose **NETWORK**. The LCD then shows the address the hotspot handed
out (typically `172.20.10.x`), and the phone can open it without giving up its
own internet.

The page has no share button, and used to: `navigator.share()` needs a secure
context, the camera serves plain HTTP on a LAN address, so the button was hidden
on every phone that ever loaded it. What it had instead was a download link, which
is what it has now — the browser saves the JPEG or the RAW and the phone's own
photos app takes it from there.

### How many connections the server should hold

`AppPlatform.maxConnections()` caps how many requests run at once; the rest
queue. A thumbnail is almost entirely *waiting* - open through FUSE, seek ~52 KB
in, read 256 KB, slice out the JPEG - so overlapping them uses the card better.
Measured on the real body with `tools/measure-thumbs.sh`, 130 thumbnails:

| slots | 130 thumbs, 32 in flight |
|---|---|
| 6 (original) | 11.0 s |
| 12 (now) | 9.1 s · 9.4 s · 9.1 s |
| 48 | 8.0 s |
| 64 | 7.9 s · 8.1 s |
| 96 | 6.4 s |

Repeat runs of one setting vary by about ±4%. **12 is the value in the build**:
a phone browser opens at most 6 connections per host, so a single phone cannot
use more than that anyway, and the larger numbers only pay off with two or three
devices pulling at once. The floor is the card, not the constant: about
20 thumbnails a second, i.e. 6-7 s for a full 130-shot grid.

The bigger lever, if the grid ever feels slow again, is to stop asking 130 times:
a thumbnail is ~7 KB, so a 300-entry RAM cache would cost about 2 MB and make
every repeat view instant. Note also that thumbnails already carry
`Cache-Control: max-age=3600`, which is why a second page load in the same browser
reads `0 ms` per thumbnail - measure with a cache-busting URL or you will be
timing the browser, not the camera.

### Development without reinstalling over USB

Install [OpenMemories: Tweak](https://github.com/ma1co/OpenMemories-Tweak) once
(it also removes the 30-minute recording limit). It can enable the **adb daemon**;
with the camera joined to your home Wi-Fi:

```bash
adb connect <camera-ip>:5555
adb install -r dist/photo-transfer.apk
adb logcat -s phototransfer
```

Its settings **do not survive a reboot** on this body, whatever the README's
"permanent" suggests: after a reboot Wi-Fi, telnet and ADB all come back disabled,
the camera is off the network, and Tweak has to be opened once to switch them on
again. (An earlier version of this document claimed the opposite from a single
measurement — but that measurement followed a reboot the script had reported as
failed, so the daemons it saw were the ones still running from before. Checked
again after a reboot somebody actually watched: everything off.)

So: every reboot costs one trip to Tweak. That is the reason the install path is
build → kill → install instead of build → reboot → install, with the kill going
through Tweak's own root shell on port 23 (see `tools/camera.sh kill`).

That turns a two-minute USB install cycle into a few seconds — but not for the
first install, and not for changes to the Wi-Fi Direct code itself.

#### Leaving the app leaves the Wi-Fi alone

`onPause` stops the server and the mode's own radio work, and nothing else. It
used to lower the radio, which cut the adb link — and, once "an app cannot switch
Wi-Fi on" was measured, also left the camera off the network until Tweak was
opened again. There is no marker file to opt out of that any more, because there
is nothing to opt out of: the camera's Wi-Fi setting is the camera's, and
OpenMemories Tweak calls its own switch a permanent connection.

#### A dev camera serves the page uncached

Assets are served `no-cache`, always. A 5-minute `max-age` is right for a camera
that never changes and wrong for one that is redeployed every few minutes — a
browser reload is *not* enough to pick up a new `app.js`, and you end up
debugging a build you installed an hour ago. The cost is ~40 KB over a ~1 MB/s
link; the saving is not asking "is my fix in this build?" ever again.

#### `am start` works only from some foreground apps

On this body `adb shell am start -n phototransfer.app/.MainActivity` is refused with
*"current activity is being kept for the user"* when our app **or the Sony
launcher** holds the foreground, but it **succeeds** when a third-party app is in
front — and starting *another* app is always allowed, even while ours is resumed.
That closes the loop, because installing needs our app out of the foreground:

```bash
tools/camera.sh deploy             # build first: it installs dist/photo-transfer.apk
tools/camera.sh deploy --no-install
```

The subcommand starts OpenMemories Tweak (which pauses our app and, with
installs, starts our app again, and saves
`/tmp/lcd.png` plus `/tmp/lcd-glass.png` — the same screenshot stretched to the
shape of the panel, 853x480 from a 640x480 framebuffer. Nothing to press.

## The panel is 16:9 showing a 4:3 framebuffer

Sony's specification for this body: *3.0" wide type TFT LCD, 921 600 dots*. "Wide"
is their word for 16:9, and 921 600 dots is 640 x 480 x 3 — a 4:3 framebuffer. So
each pixel is 4/3 as wide as it is tall, and the ratio is exact where a ruler is
not: 16:9 at a 3.0" diagonal is 66.4 x 37.4 mm, and measuring the glass by hand
gives 66 x 37 mm.

Two things follow, both derived from `(16/9)/(4/3)` rather than from a measurement:

* anything that has to *look* square is drawn taller than it is wide by 4/3. The QR
  plate measures 315 x 419 in the framebuffer (0.752) and 419 x 419 on the glass
  (1.000), which is the check that the compensation is right;
* screenshots are stretched by the same factor — `tools/lcd-glass.sh`, 640x480 to
  853x480 — because a 4:3 capture of a 16:9 panel misrepresents the camera the way
  a 4:3 photograph of a 16:9 film would.

## The freeze, and what the radio will and will not do

Two things learned the hard way on a real body, both of them about *where* a call
is made.

### An app cannot switch the camera's Wi-Fi on

`WifiManager.setWifiEnabled(true)` returns without an exception and does nothing:
seven seconds later `getWifiState()` is still `WIFI_STATE_DISABLED` (1), and the
scan list and the saved-network list are both empty. Measured on fw 3.21:

```
00:07:29  known: (none)
00:07:29  in the air: (none)
00:07:33  scan: radio still off (state 1, attempts 4)
```

Only Sony's own setting brings it up — `MENU → Wireless`, or OpenMemories Tweak.
So **network mode requires the camera's Wi-Fi to be switched on beforehand**, and
the honest thing the app can do is say so on the LCD instead of reporting "no
networks saved" (which is what it used to say, and it sends people hunting for a
setting that is already correct).

### Never switch the radio off on the way out either

OpenMemories Tweak calls its Wi-Fi checkbox a *permanent* connection to the access
point, and it lives in `Backup.bin`, so the camera comes back on the network after
a reboot on its own. An app that switched the radio off when it was left was
therefore silently undoing the user's own setting — and, since an app cannot
switch it back on, the camera then stayed off the network until Tweak was opened
again. Leaving the app now stops the server and nothing else.

### Never switch the radio off to change mode

Hotspot mode hands the radio to Sony's `DirectManager`; station mode asks the
`WifiManager` for it. Both used to disable the radio when they stopped, and since
an app cannot switch it back on, `Fn` from hotspot to network left the camera
with no Wi-Fi at all — the panel said "looking for a known Wi-Fi…" forever and
the only cure was Tweak. Switching modes now touches nothing but its own mode;
exactly one place switches the radio off, and that is `onPause` when the app is
left.

Verified on the body, hotspot to network with no manual Wi-Fi step:

```
00:09:32  mode: switched to network
00:09:33  known: wifi
00:09:33  in the air: wifi, Purplery, Speedport-272018, …
00:09:33  known and visible: wifi(-69)
00:09:33  joining wifi (id 0) -> true
00:09:42  joined wifi as 192.168.80.165 (gateway 192.168.80.1)
```

The radio was up the instant station mode asked for it, and `/__dev/state`
answered 8 ms later — the UI thread was never inside a Wi-Fi call.

### The black panel: never install over a running app

The symptom is unmistakable once you have seen it: the LCD goes black and no key
does anything, while the process is alive and its HTTP server still answers.

```
$ adb shell dumpsys window | grep phototransfer
  Window{4e5d3f0 phototransfer.app/...MainActivity paused=false} layer=21020
  Window{4de45d8 Starting phototransfer.app paused=false}  ownerPid=435 layer=21025
```

`ownerPid=435` is `system_server`: that is Android's *starting* window, the black
placeholder shown while an app launches, sitting above our window. It only goes
away when the app's first frame is drawn — and the app's UI thread is parked in

```
"main"  <-- UI  RUNNABLE
    at android.view.Surface.lockCanvasNative(Native Method)
    at android.view.ViewRoot.draw(ViewRoot.java:1456)
```

so that frame never comes. The trigger is installing the APK **while the app is
running** — foreground or background makes no difference, and pushing it out of
the foreground first is not enough (measured twice). `tools/camera.sh deploy`
therefore refuses to install while the process exists and says what to do instead:

```
$ tools/camera.sh deploy
refusing to install: phototransfer.app is running (pid 1619).
  tools/camera.sh reboot            # then run deploy again
  tools/camera.sh deploy --force    # install anyway, then reboot
```

A boot takes a few minutes on this body, so `camera.sh reboot` polls for up to
five and reports when the camera is back.

Recovery without the battery:

```bash
tools/camera.sh reboot
```

### Wi-Fi calls do not belong on the UI thread

The freeze above is not a Wi-Fi bug, and it is worth saying so because the first
diagnosis here blamed one. But every `WifiManager` and `DirectManager` call is a
synchronous binder call into a service that can stop answering while the radio is
being switched, and the UI thread is the worst place to discover that: the panel
would freeze while the process kept serving HTTP, which looks identical to the
black-screen quirk and is just as hard to get out of.

So all of it runs on one long-lived thread (`WifiAgent`), in submission order,
with results posted back to the UI thread for the views. One queue rather than
one thread per mode also means "stop Direct, then start station" cannot be
reordered.

The card log is written the same way. `PHOTOXFR/LOG.TXT` goes through Sony's FUSE
layer, where a write costs milliseconds or stalls while the storage service is
busy, and `log()` is called on the UI thread for every keypress. Lines are queued
and written by one daemon thread; logcat still gets each line immediately, which
is what a crash investigation needs.

## Logging, and what it costs the card

On from the moment the app starts until it is left, and it goes to two places:

| | |
|---|---|
| `PHOTOXFR/LOG.TXT` on the card | appended, rotated at 64 KB into `LOG1.TXT`, so at most ~128 KB ever sits there |
| logcat | every line, immediately, in RAM — which is what a crash needs, since the card copy is batched |

Both are written for every request (`GET /api/thumb 200 1164B 71ms`), every
keypress, every mode change, each battery change, the card walk and the Wi-Fi
scan results. `/api/log` serves the card copy, which is how a phone or a laptop
reads the camera's mind without a cable.

Measured over a day of hard use (installs, mode switches, a few hundred
thumbnails): **871 lines, 42 KB, 48 bytes a line**. One RAW is 25 MB, so a whole
day of logging is about one six-hundredth of one photograph.

**Writes are batched for up to 500 ms**, or 64 lines, whichever comes first. Each
line used to mean its own open/append/close through Sony's FUSE layer — a file
open, a cluster write, a FAT update and a directory touch for sixty bytes — and a
phone scrolling the grid asks for twenty thumbnails a second. That was twenty of
those per second on the card holding the photographs; now it is at most two.

Does that wear the card? Less than the photographs do. An SD card is not raw
flash: its own controller runs a flash translation layer and wear-levels across
the whole device, so appending to the same file offset does **not** rewrite the
same physical cells — the mapping is invisible to the filesystem, and nothing in
Android can pin a write to a physical block. What a repeated small append does
cost is write amplification (a 48-byte line arrives as a cluster plus metadata),
which is why the batching matters more for speed than for endurance. The honest
conclusion: at this volume, logging is free; if it ever became gigabytes, the
answer would be to log less, not to move it, because there is nowhere to move it
to — the alternative is the camera's internal flash, which is smaller, has no
filesystem we may write to, and is the one thing that cannot be replaced.

## Diagnosing a report from a stranger

Somebody has a phone, a camera and a problem. You have a text file. This is what
should be in it, and what to look at first.

**What to ask for.** `PHOTOXFR/LOG.TXT` from the card, or — easier for them —
`http://<camera>:8080/api/log?lines=2000` in a browser, saved as text. Ask for the
whole file: the interesting part is usually the twenty lines *before* what they
noticed.

**What the app writes by itself.**

| line | why it is there |
|---|---|
| `photo-transfer 0.1.0 (1) on ILCE-6000 fw 3.21, camera up 107s, heap max 24 MB, card free 3551 MB` | which build, on what body, in how much room |
| `session start at uptime 107s, camera clock 2026-12-10 16:10` | when, in the camera's own time — and whether the previous session ended (`the previous session did not exit cleanly` when it did not) |
| `first client: 192.168.80.138 — Mozilla/5.0 (iPhone…)` | which browser asked first; "the grid is empty" means something different on an iPhone |
| `CRASH: uncaught java.lang.IllegalStateException …` + stack + heap + last request | the whole point: a crash writes its own trace to the card, then flushes it, because the card copy is batched and a dying process has no time. Verified on the body: the whole stack reached the card before the process died |
| `session end: 142 requests, 3.4 MB sent, 2 failed, peak 6 connections, up 613s, heap 4.6 / 24 MB` | the fingerprint of a healthy session, for comparison |
| `GET /api/thumb 200 1164B 71ms` | every request: what, how big, how long — without the query string, so a browsing session does not write somebody's filenames to the card twenty times a second |
| `GET /api/preview 404 71B 4ms  for /api/preview?p=PRIVATE/AVCHD/…` | a *failure* names the file, because that is the one case where the filename is the thing you need |
| `  because: no preview: the clip has no thumbnail beside it on the card` | the *reason* under a failure, so a 404 does not need a trip to the source |
| `  SLOW` after a request line | anything over 1.5 s, which is where "it feels stuck" starts |
| `link: -73 dBm, 26 Mbps` | signal at the moment of joining: "it is slow" is usually a signal question |
| `router failed: …` + frames | an exception in the request path, including `OutOfMemoryError`, which would otherwise kill a connection thread silently |
| `client: error: TypeError: … (app.js:412)` | a JavaScript fault reported by the page itself, else invisible: every request is a 200 and the grid is simply empty |

A crash on this body takes the **whole camera** down, not just the app: the panel
goes black, the camera reboots, and it is off the network for about a minute and a
half. So a reporter saying "it restarted by itself" and a log with a `CRASH` block
followed by a fresh session that says *"the previous session did not exit
cleanly"* are the same event, and the card is the only place the trace survived.

**Reading it.** Bottom up, and in this order: was there a `CRASH`? is there a
`session end` (a session without one died with the camera or the app)? are the
`because:` lines pointing at one file or at everything? do the request times grow
as the session goes on (a leak or a hot card) or are they flat (waiting for the
phone)? The `SLOW` markers are the shortest path to "which endpoint hurts".

**Time.** The Android subsystem's clock starts at zero when the camera boots, so
line timestamps are *uptime*, not time of day: `00:42:07` means the camera had
been on for 42 minutes. Only the `session start` line carries a real date, and it
takes it from the card, whose clock belongs to the camera and does not lie. A log
spanning several sessions can be ordered by those lines.

**What is deliberately absent.** No request bodies, no file contents, no
credentials, no Wi-Fi keys: the log says *which* path and *how big*, never what is
in it. `PHOTOXFR/LOG.TXT` is rotated at 128 KB into `LOG1.TXT`, so a report can
never be gigabytes.

## Known unknowns

* **`DirectManager` getter names.** `setDirectEnabled`, `getConfigurations`,
  `startGo(int)`, and `DirectConfiguration.getSsid/getPreSharedKey/getNetworkId`
  come from PMCADemo's working code. If a body names them differently, the
  reflection throws and the LCD says so; the fix is one string each.
* **Auto-power-off.** The intent action and `apo_info` values are the ones
  PMCADemo uses. There may be a second mechanism on some bodies
  (`Recipe Lab` renews a broadcast every minute), so if the camera still sleeps
  after ~60 s, that is the next thing to add.
* **The LCD layout.** Designed for a 640×480-ish landscape screen at 14 dp
  padding. It may need the QR shrunk to 180 dp or the text sizes dropped by a
  point on the real panel.
* **Card access.** `Environment.getExternalStorageDirectory()` on these bodies is
  the card through Sony's FUSE layer, which takes **DOS 8.3 names only** and is
  slower than a raw filesystem. The walk is cached for 5 s for that reason.
* **Battery.** Wi-Fi plus a lit screen is the expensive combination. Expect a
  handful of percent per ten minutes of browsing.

## Uninstall

`MENU → Application → Application Management → Manage and Remove → Photo Transfer`.
Nothing on the card is touched, and no camera setting is changed — this app only
writes `PHOTOXFR/LOG.TXT`.

## Gotchas found on the real body

* **The panel is 640×480.** Two independent sources agree: 921,600 dots is
  exactly 640×480×3 (RGB), and [A6000-DOOM](https://github.com/EfelerGibi/A6000-DOOM)
  draws "onto the camera's 640×480 panel with a 40 px letterbox". The *window* is
  a different matter — the status bar and any system chrome reduce it — so the
  layout now divides the width by weight (3:2) instead of assuming dp→px, the QR
  keeps itself square with `adjustViewBounds`, and the theme is
  `Theme.NoTitleBar.Fullscreen` to claim the whole panel. The app also writes the
  measured screen size, density and font scale to the log on every start
  (`layout: screen … density …`), so the next surprise is a number, not a guess.
* **Android draws its own title bar above the app**, showing the activity label
  — a second "Photo Transfer" over a 480 px panel. `android:theme="@android:style/Theme.NoTitleBar"`
  on the `<application>` removes it and gives the QR back ~30 px. The label
  still has to be `@string/app_name` for the Application List (below), and
  `Theme.NoTitleBar.Fullscreen` would also hide the status bar if wanted.
* **`pmca-console install` works in either USB mode.** The camera reports
  `054c:07c4` in Mass Storage and `054c:06a8` in MTP; the installer picks the
  matching driver (`libusb-MSC` or `libusb-MTP`) by itself, so the menu setting
  matters less than the guides suggest — what matters is that the card is in and
  the camera is awake.
* **The Application List took the label from `resources.arsc`, not from the
  manifest.** With `android:label="Photo Transfer"` written literally in the
  manifest, the camera listed the app as `phototransfer.app.mainactivity`. The string
  has to live in `res/values/strings.xml` and be referenced as
  `@string/app_name` — same for the icon, which is now declared on the activity
  as well as the application.
* **Several remembered Wi-Fi networks**: Android joins whichever it ranks
  highest. To choose, use the camera's own `MENU → Wireless → Access Point Set.`
  — the app joins whatever that produces and reports it. (A picker on the LCD was
  considered and dropped: it needs the key mapping, and the camera menu already
  does it.)
* **NFC** is Sony's own static tag on this generation; the app probes
  `NfcAdapter.getDefaultAdapter()` at start-up and writes the verdict to
  `PHOTOXFR/LOG.TXT` (`nfc: no adapter` / `adapter present, enabled=…`).

## Risks, honestly

Installing apps the way Sony's closed store used to is well trodden on this
generation (OpenMemories has been doing it since 2016) and nothing is flashed:
the firmware is untouched, and the app is removed from the menu like any other.
It is still official-adjacent software doing unofficial things. If you are not
comfortable with that, the wired alternative — `USB Connection → MTP` plus a
micro-USB-to-USB-C cable into the Fairphone's Files app — needs no software at
all, and is 10–20× faster.
