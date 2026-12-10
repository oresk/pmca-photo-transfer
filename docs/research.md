# What already existed, and why this got built anyway

Condensed notes from the survey that started this project (late 2026). Kept so
that nobody has to rediscover it.

## The two facts that shape every design

1. **The α6000 is an Android camera.** CXD90014 SoC, 4× Cortex-A5, an Android
   2.3.7 subsystem added in firmware 1.10 to run Sony's PlayMemories Camera Apps
   (PMCA). `MENU → Application` is the test: no menu, no apps, and no
   enthusiast path either — which is why the a6400 and everything after it is out.
2. **Its Wi-Fi does about 1 MB/s.** 2.4 GHz 802.11n plus a slow card bus. That is
   ~1 s for a 1616×1080 preview, ~8 s for a 24 MP JPEG, ~25 s for a RAW. Anything
   that "just syncs everything" is unusable; anything that browses previews and
   pulls originals on demand feels fine. A USB-C card reader does 7 MB/s+ — this
   project is about convenience, never throughput.

## Projects worth knowing

| project | what it is | what to take from it |
|---|---|---|
| [ma1co/Sony-PMCA-RE](https://github.com/ma1co/Sony-PMCA-RE) | installs APKs on these cameras the way Sony's closed store did; Python, MIT, no extra keys needed | the install path (`pmca-console install -f`) |
| [PMCA-RE RELOADED](https://github.com/masterflai/pmca-re-reloaded) | Rust rewrite, GUI, firmware/settings tools | alternative installer, needs imported Sony key material for apps |
| [ma1co/PMCADemo](https://github.com/ma1co/PMCADemo) | Sony's own demo app | `WifiDirectActivity`: the whole Wi-Fi Direct sequence, and `BaseActivity`'s `APO/NO` + `AppInfoReceive` broadcasts |
| [voxivoid/recipe-lab-sony-pmca](https://github.com/voxivoid/recipe-lab-sony-pmca) | film-simulation app for exactly these bodies; its *Transfer to phone* is the closest prior art | GPL-3. Its `docs/DEVELOPMENT.md` documents the hotspot lifecycle, the ARW preview walk and a protocol-7 server; its measured 1 MB/s is the number used here |
| [Melnikoff07/proyavka](https://github.com/Melnikoff07/proyavka) | camera app that **pushes** new frames to your server over HTTPS; MIT | the opposite topology (camera → server), a Wi-Fi picker on the LCD, `sent.txt` bookkeeping |
| [schnatterer/pmcaFilesystemServer](https://github.com/schnatterer/pmcaFilesystemServer) | serves the camera's filesystem over HTTP — both hotspot and station mode — with plain link lists | proof the stack works end to end; its web UI is three `<ul>`s of links, which is the gap this project fills |
| BI2QFA/SonyFTP | FTP server rooted at the card | RAW over FTP without Sony's app |
| [schorschii/ImagingEdge4Linux](https://github.com/schorschii/ImagingEdge4Linux) | reverse-engineered the **stock** "Send to Smartphone" SOAP API on port 64321 (ILCE-6000 confirmed) | a phone app that needs *no* camera-side install at all — JPEG only, and you must walk the camera menu every time |
| [voxivoid/a6000-qemu](https://github.com/voxivoid/a6000-qemu) | full-system QEMU emulation of firmware 3.21 | the deepest option for camera-side testing, but it needs a NAND dump of your own body |

## Why not just use Sony's app

Imaging Edge Mobile still lists the α6000 and still works (7.8.2 shipped in
October 2025). It is not *broken* — it is unpleasant: a menu dance on the
camera before every session, per-photo selection, 2 MP or original and nothing in
between, no RAW, and a Wi-Fi handshake that fails often enough that people give
up and use a cable. The Creators' App, which replaced it, does not support the
α6000 at all.

## Why a web page instead of a phone app

* Nothing to install, nothing to provision, no store, no expiry.
* iOS cannot join a Wi-Fi network from inside an app without Apple's
  `NEHotspotConfiguration` entitlement; a browser plus a `WIFI:` QR code does it
  with the system camera.
* Android 9+ blocks cleartext HTTP for apps, but not for URLs a user types or
  taps — and the camera has no HTTPS to offer.
* `navigator.share({files})` would give a real OS share sheet on both platforms,
  but it needs a secure context and the camera can only serve plain HTTP on a LAN,
  so the page hides it and hands the file to the browser's own download instead.

The cost: no background sync, no auto-import into the gallery, nothing while the
tab is closed. For "I am at a café and want to post this one", that trade is
right. It would be the wrong trade for a photojournalist dumping a card nightly.

## Misc facts collected on the way

* PlayMemories apps must be built for **Android API 10**; debug and release
  certificates are both accepted; signing is **v1 only**.
* The card is reached through Sony's FUSE layer at `/mnt/sdcard`, which accepts
  **DOS 8.3 names only** (`RECIPLAB`, `PHOTOXFR`, `LOG.TXT`).
* `Build.MODEL` is `ScalarA` on every body; the real name comes from
  `com.sony.scalar.sysutil.ScalarProperties` by reflection.
* Stock key shortcuts are scan codes, not key codes (MENU 514, centre 232,
  wheel 522/523, trash 595 on the α6000).
* The camera's own servers: `Smart Remote Control` JSON-RPC on :8080,
  `Send to Smartphone` SOAP on :64321, `Send to Computer` PTP/IP — all
  reverse-engineered, all reachable without installing anything, none of them
  pleasant to use.
* USB wiring: the camera is micro-USB 2.0; `USB Connection → MTP` plus an
  OTG-capable Android phone gives a file browser over USB at 10–20 MB/s and needs
  no software at all. Keep it as the bulk-import path.
