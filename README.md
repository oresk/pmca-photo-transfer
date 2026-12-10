# Photo Transfer

Photos from a Sony camera, in a phone's browser. The camera serves its own memory
card over Wi-Fi and the phone opens a page. Nothing is installed on the phone.

![the page on a phone](docs/screens/framed-phone.png)

Needs a camera that runs PlayMemories Camera Apps — `MENU → Application` has to
exist. Tested on an ILCE-6000, firmware 3.21. The phone needs a browser; anything
from the last ten years works.

## Install

1. Download `photo-transfer.apk` from [Releases](https://github.com/oresk/pmca-photo-transfer/releases).
2. Camera: `MENU → Setup → USB Connection → Mass Storage`, then plug in USB.
3. On the computer, using [Sony-PMCA-RE](https://github.com/ma1co/Sony-PMCA-RE):
   `pmca-console install -f photo-transfer.apk`, or the GUI's *Install app* →
   *Select an apk*.
4. The camera switches modes by itself for about a minute. Wait for
   `Task completed successfully` on the computer, not for the camera's screen.
5. Unplug, power-cycle, then `MENU → Application → Application List → Photo Transfer`.

An early build was installed as `camweb.app`. If that one is still on the camera,
remove it from the Application List first; Android treats the two as unrelated apps.

## Use

Start Photo Transfer on the camera. It raises its own Wi-Fi network and shows a
code to join it.

1. On the phone, join the network named on the panel — scan the first code, or type
   the name and password. The phone will complain that this network has no internet.
   Stay connected.
2. Scan the second code, or type the address printed above it.
3. The page opens on the card. Tap a photo, then **Share**, **JPEG** or **Original**.

![the camera panel in hotspot mode](docs/screens/framed-camera-hotspot.png)

One code at a time; the wheel, the four-way or `AEL` steps to the other. The bottom
line is the battery, and it is the camera's.

## The page

The grid is every shot on the card, newest first, grouped by day. Filters across
the top narrow it to JPEG, RAW or video; **New** shows what arrived since the phone
last looked. A RAW+JPEG pair is one tile, because it is one photograph.

Tap a tile to open it full screen. The viewer shows the 1616×1080 JPEG that Sony
already stores inside each RAW, with the exposure facts underneath. **Share** hands
the file to the phone's own share sheet, so Instagram, WhatsApp or Signal is one tap
away. **Original** downloads the file. Long-pressing the photo also works.

On a laptop the same page uses the width it has:

![the page on a laptop](docs/screens/framed-laptop.png)

## The other mode: the camera joins your Wi-Fi

`Fn` switches between the camera's own hotspot and joining a network the camera
already knows (`MENU → Wireless → Access Point Set.` on the camera stores those).
In network mode the phone keeps its internet, and any computer on that network can
open the page.

![the camera panel in network mode](docs/screens/framed-camera-network.png)

Network mode needs the camera's Wi-Fi switched on — Sony's own setting, or
*Enable Wifi* in [OpenMemories Tweak](https://github.com/ma1co/OpenMemories-Tweak).
An app cannot switch it on, so if the panel says the Wi-Fi is off, that is where to
turn it on. Hotspot mode needs nothing.

## Keys

| key | does |
|---|---|
| `MENU` | leave. Asks first; `MENU` again stays |
| `Fn` | switch hotspot ⇄ network. Asks first; `Fn` again cancels |
| `centre` | answer the question, or retry a network search that found nothing |
| wheel, four-way | show the other code |
| `AEL` | open the debug panel in the space under the address |
| playback, trash | ignored while serving |

The debug panel is for when something is slow or stuck: requests served, requests
in flight, the newest request and how long it took, the last card walk, how long
the server has been up, and the app's heap.

![the debug panel](docs/screens/framed-camera-debug.png)

## What it does not do

- **No video playback.** Clips appear in the grid with their thumbnail and can be
  downloaded. Browsers have no AVCHD decoder, so `.MTS` will never play.
- **No multi-select or ZIP.** One photo at a time, through the share sheet or the
  download link. A phone's photo picker is the usual way to send a batch anyway.
- **Nothing writes to the card.** There is no upload, no delete, no rename: the
  server has no write path at all.

## If something is wrong

| | |
|---|---|
| page will not load | the camera has to be on the Photo Transfer screen; the phone has to be on the camera's network |
| network mode finds no Wi-Fi | the camera's Wi-Fi is off at Sony level. Turn it on with OpenMemories Tweak or `MENU → Wireless` |
| panel is black and no key answers | reboot the camera. Installing the APK while the app is running causes this |
| photos are slow to appear | 2.4 GHz Wi-Fi and a slow card bus: ~1 MB/s, so the grid fills at about 20 thumbnails a second |

Every session writes `PHOTOXFR/LOG.TXT` on the card, rotated at 128 KB. It holds
what the app did, request by request, including crash traces. `http://<camera>:8080/api/log?lines=2000`
prints it without unplugging anything. [docs/camera.md](docs/camera.md) explains how
to read one.

## Security

No authentication and no TLS: whoever is on that network can read the card, and on
a home Wi-Fi that is everyone on the home Wi-Fi. There is no write path, so nothing
can be changed or deleted through the page. The `/__dev/…` routes (drive the LCD
from a laptop) only answer while adb is enabled on the camera. No Sony keys,
firmware images or signing material are in this repository.

## Development

`core/` is the server, `web/` is the page, `android/` is the camera shell, and the
same files run on a laptop with a synthetic card:

```bash
tools/setup-toolchain.sh     # JDK 17, Android build-tools, platform android-10
tools/dev.sh                 # fake card, build, serve on :8080
tools/check.sh               # 38 assertions across the protocol
tools/build-apk.sh           # dist/photo-transfer.apk
```

`core/` compiles against the camera's own API level (`platforms/android-10`), so
anything newer than Android 2.3.7 fails on this machine rather than on the camera.
The page is plain ES5 with no build step, because the camera serves it from inside
the APK.

Nothing in the repository refers to a specific camera address: copy
`tools/local.conf.example` to `tools/local.conf` (gitignored) and put yours in it,
or pass `HOST=` per call.

## Documentation

| | |
|---|---|
| [docs/camera.md](docs/camera.md) | the camera itself: measured quirks, keys, logging, signing, how to read a bug report |
| [docs/protocol.md](docs/protocol.md) | the HTTP API, endpoint by endpoint |
| [docs/screens.md](docs/screens.md) | every state of the page, and of the panel |
| [docs/release.md](docs/release.md) | the release checklist: version, checks, signed tag, digests |
| [docs/research.md](docs/research.md) | what already existed and why this was built anyway |

## Licence

MIT, see [LICENSE](LICENSE). The QR encoder in `core/src/io/nayuki/` is Project
Nayuki's (MIT, vendored with its header) — see [THIRD-PARTY.md](THIRD-PARTY.md).
