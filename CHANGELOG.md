# Changelog

## 0.1.1 — 2026-12-10

* **The share button is gone.** It never appeared: Web Share needs a secure context,
  the camera serves plain HTTP on a LAN address, so the page hid it on every load.
  The viewer offers what worked — **JPEG** to download what you are looking at,
  **RAW** when the shot has a pair.
* **An icon drawn for the real slot.** Sony's launcher tile is 208×175 with a 72×96
  icon view, and 72×96 is a square on this panel because the glass is 16:9 showing a
  4:3 framebuffer. The old icon was a square 96×96 in the mdpi bucket: small and
  stretched.
* **Diagnostics for the day it goes wrong.** A crash writes its stack to the card and
  flushes it past the 500 ms write batch. Each session opens with build, body, uptime,
  heap and free space; closes with requests, bytes, failures, peak connections and
  heap. A failed request names the file it was about, anything over 1.5 s is marked
  `SLOW`, and the page reports its own JavaScript errors.
* The QR plate is drawn 4:3 so it reaches the eye square, and `tools/lcd-glass.sh`
  rescales screenshots to the shape of the glass (853×480 from 640×480).
* `tools/camera.sh` refuses to install over a running copy, kills through Tweak's root
  shell instead of rebooting, and verifies the app actually came to the front.

## 0.1.0 — 2026-12-10

First release. Photos from a Sony PlayMemories camera in a phone's browser: the
camera serves its own card over Wi-Fi, thumbnails come out of each file's Exif, the
viewer shows the 1616×1080 JPEG inside every RAW, RAW+JPEG pairs collapse to one
tile, and the camera's LCD carries the QR codes, the address, both modes and a debug
panel. Verified on an ILCE-6000, firmware 3.21.
