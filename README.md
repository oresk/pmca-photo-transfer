# Photo Transfer

[![ci](https://github.com/oresk/pmca-photo-transfer/actions/workflows/ci.yml/badge.svg)](https://github.com/oresk/pmca-photo-transfer/actions/workflows/ci.yml)

Photos from a Sony camera, served over the camera's own Wi-Fi and viewed in a
browser: the phone in your hand, or any computer on the same network. Nothing to
install except the app on the camera.

<table>
<tr>
<td><img src="docs/screens/01-grid-dark.png" width="320" alt="the page on a phone"><br>
<sub>the page on a phone</sub></td>
<td><img src="docs/screens/lcd-hotspot-glass.png" width="480" alt="the camera's panel in hotspot mode"><br>
<sub>the camera's panel: the network to join, and its code</sub></td>
</tr>
<tr>
<td colspan="2"><img src="docs/screens/15-desktop-grid.png" width="820" alt="the same page on a laptop"><br>
<sub>the same page on a laptop</sub></td>
</tr>
</table>

Needs a camera that runs PlayMemories Camera Apps — `MENU → Application` has to
exist. Tested on an ILCE-6000, firmware 3.21.

## Install

1. Download `photo-transfer.apk` from [Releases](https://github.com/oresk/pmca-photo-transfer/releases).
2. Camera: `MENU → Setup → USB Connection → Mass Storage`, then plug in USB.
3. On the computer, with [Sony-PMCA-RE](https://github.com/ma1co/Sony-PMCA-RE):
   `pmca-console install -f photo-transfer.apk`, or the GUI's *Install app* →
   *Select an apk*.
4. The camera switches modes by itself for about a minute. Wait for
   `Task completed successfully` on the computer, not for the camera's screen.
5. Unplug, power-cycle, then `MENU → Application → Application List → Photo Transfer`.

## Use

Start Photo Transfer on the camera. It raises its own Wi-Fi network and shows a QR
code for it.

1. On the phone, join the network named on the panel — scan the first code, or type
   the name and password. The phone will say this network has no internet. Stay
   connected.
2. Scan the second code, or type the address printed above it.
3. The page opens on the card.

## The page

The grid is every shot on the card, newest first, grouped by day. Across the top,
filters narrow it to JPEG, RAW or video, and **New** shows what arrived since this
phone last looked. A RAW+JPEG pair is one tile, because it is one photograph.

Tapping a tile opens it full screen: the 1616×1080 JPEG that Sony already stores
inside each RAW, with the exposure facts underneath. **JPEG** downloads the file
you are looking at, **RAW** downloads the raw when the shot has one.

## The other way: the camera joins your Wi-Fi

`Fn` switches between the camera's own hotspot and joining a network the camera
already knows — the ones in its `MENU → Wireless → Access Point Set.` list. In
network mode the phone keeps its internet, and any computer on that network can
open the page.

<img src="docs/screens/lcd-network-glass.png" width="420" alt="network mode panel">

Network mode needs the camera's Wi-Fi switched on: Sony's own setting, or *Enable
Wifi* in [OpenMemories Tweak](https://github.com/ma1co/OpenMemories-Tweak). An app
cannot switch it on. Hotspot mode needs nothing.

## Keys

| key | does |
|---|---|
| `MENU` | leave; asks first, `MENU` again stays |
| `Fn` | switch hotspot ⇄ network; asks first, `Fn` again cancels |
| `centre` | answer the question, or retry a network search that found nothing |
| wheel, four-way | show the other QR code |
| `AEL` | open the debug panel in the space under the address: requests, the newest one and its latency, the last card walk, uptime, heap |
| playback, trash | ignored while serving |

## Security

No authentication and no TLS: whoever is on that network can read the card, and on
a home Wi-Fi that is everyone on the home Wi-Fi. Nothing writes to the card — no
upload, no delete — so nothing there can be changed through the page. The
`/__dev/…` routes only answer while adb is enabled on the camera. No Sony keys,
firmware images or signing material are in this repository.

## Development

`core/` is the server, `web/` is the page, `android/` is the camera shell. The same
files run on a laptop against a synthetic card:

```bash
tools/setup-toolchain.sh     # JDK 17, Android build-tools, platform android-10
tools/dev.sh                 # fake card, build, serve on :8080
tools/check.sh               # 44 assertions across the protocol
tools/build-apk.sh           # dist/photo-transfer.apk
```

`core/` compiles against the camera's own API level (`platforms/android-10`), so
anything newer than Android 2.3.7 fails here instead of on the camera. The page is
plain ES5 with no build step, because the camera serves it out of the APK.

No camera address is in the repository: copy `tools/local.conf.example` to
`tools/local.conf` (gitignored), or pass `HOST=` per call. More in
[docs/camera.md](docs/camera.md); the API is in [docs/protocol.md](docs/protocol.md).

## Licence

MIT, see [LICENSE](LICENSE). The QR encoder in `core/src/io/nayuki/` is Project
Nayuki's (MIT, vendored with its header) — see [THIRD-PARTY.md](THIRD-PARTY.md).
