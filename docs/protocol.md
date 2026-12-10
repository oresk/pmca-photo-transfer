# The protocol

Plain HTTP/1.1 on port 8080, no authentication, no cookies, no TLS. One
response per connection (`Connection: close`), bodies streamed in 32 KB chunks,
and at most twelve connections at once on the camera (six in the simulator,
where the link is not the point). Every path is a path **relative to the card
root** with `/` separators, and every path is canonicalised: `..`, `.`, empty
segments, absolute paths, backslashes and symlinks leading out are refused with
400.

**There is no write path.** The server cannot modify the card, in any mode, by
any request.

## `GET /api/info`

```json
{"app":"photo-transfer","version":"0.1.0","protocol":1,
 "model":"ILCE-6000","firmware":"3.21","count":260,
 "card":"/mnt/sdcard"}
```

`count` is how many entries the last `/api/files` returned, or `-1` before that
has happened. It is deliberately **not** computed here: on the camera a card
walk of 260 files costs seconds through Sony's FUSE layer, and the page fetches
`/api/info` and `/api/files` in parallel at start-up. The client uses `model`
for its title and gets everything else from the listing.

## `GET /api/files[?since=&limit=&kind=&refresh=1]`

Newest first, equal timestamps by path descending.

```json
{"count":260,"files":[
  {"p":"DCIM/100MSDCF/DSC06395.JPG","s":10059776,"t":1763396172000,"k":"jpg"},
  {"p":"DCIM/100MSDCF/DSC06395.ARW","s":25690112,"t":1763396172000,"k":"arw"}
]}
```

| field | meaning |
|---|---|
| `p` | path relative to the card root, the card's own spelling |
| `s` | size in bytes |
| `t` | modification time, epoch **milliseconds** |
| `k` | `jpg`, `arw`, `mp4` or `mts` |

There is no orientation field on purpose: reading it means opening every file,
which doubled the walk on a real 260-file card. Orientation travels with the
picture instead — see below.

What is listed, and from where:

| location | what |
|---|---|
| `DCIM/**` | `.JPG`, `.JPEG`, `.ARW`, `.MP4` (any case), all DCF folders |
| `MP_ROOT/**` | MP4-mode clips, thumbnail beside them (`MAHnnnnn.THM`) |
| `PRIVATE/M4ROOT/CLIP` | XAVC S clips, thumbnail in `PRIVATE/M4ROOT/THMBNL/CnnnnT01.JPG` |
| `PRIVATE/AVCHD/BDMV/STREAM` | AVCHD `.MTS` — listed, but no preview exists on the card |
| everything else | never listed: `AVF_INFO`, `DCIM/.thumbnails`, dot-folders, `RECIPES`, the rest of `PRIVATE` |

`since` keeps only files modified after that epoch-ms value (the client's "New"
filter needs it, but computes it locally today). `limit` caps the number of
entries. `kind` filters to one of the four.

The listing is cached for 30 s on the camera and 5 s in the simulator, because
walking 260 files through the card's FUSE layer is not free. `refresh=1` forces
a new walk — that is what the page's Rescan button sends, and what you want
after the camera has been writing to the card.

## `GET /api/thumb?p=<path>` and `GET /api/preview?p=<path>`

Both return `image/jpeg` with an `X-Orientation` header and
`Cache-Control: max-age=3600`. Nothing is ever decoded on the camera; these are
bytes copied out of the file.

**Orientation is written back into the JPEG.** The bytes lifted out of a TIFF
carry no Exif of their own, so when the file's orientation is not 1 the server
prefixes a 34-byte APP1 segment containing exactly one tag (`0x0112`). Browsers
then rotate the picture themselves, the same way they do for a JPEG straight off
the card — which is why the phone side has no rotation code at all, and why a
portrait shot is never rotated twice.

| file | `thumb` (grid) | `preview` (viewer) |
|---|---|---|
| `.JPG` | Exif IFD1 thumbnail, ~160×120, ~1.5 KB | **the file itself** (~8 MB) |
| `.ARW` | IFD1 thumbnail, ~160×120, ~1.4 KB | the JPEG in IFD0 or a SubIFD, ~1616×1080, ~200 KB |
| `.MP4` (XAVC S) | `THMBNL/CnnnnT01.JPG` | the same thumbnail, full size |
| `.MP4` (MP4 mode) | the `.THM` beside it | the same |
| `.MTS` | none — `404 {"error":"no preview"}` | none |

Serving the whole JPEG for a JPEG's preview is deliberate: it is what gets
shared, it is already in the browser's cache after the first open, and a camera
JPEG has no bigger preview inside it to use instead.

A `.JPG` served whole already carries its own Exif, so nothing is injected
there; the extracted thumbnails and ARW previews get the synthetic segment. The
`X-Orientation` header is kept for clients that would rather rotate themselves.

## `GET`/`HEAD /api/file?p=<path>`

The original bytes, `Content-Disposition: attachment`, `Accept-Ranges: bytes`.

* `Range: bytes=a-b`, `bytes=a-`, `bytes=-n` → `206` with `Content-Range`
* a range starting past the end → `416` with `Content-Range: bytes */total`
* a malformed or multi-range header → ignored, `200` with the whole file

## Refusals

| status | when |
|---|---|
| 400 | malformed path, `..`, absolute path, backslash, symlink out of the card |
| 403 | reserved; nothing is writable so nothing can be forbidden today |
| 404 | no such file, no preview, unknown endpoint |
| 405 | any method other than `GET`/`HEAD`, with `Allow: GET, HEAD` |
| 500 | the card could not be read |
| 416 | unsatisfiable `Range` |

Errors are JSON: `{"error":"no such file"}`.

## `GET /api/exif?p=<path>`

The facts line under the photo, read from the file's own Exif on the camera so
the phone never downloads 25 MB to show "1/80 s · f/5.6 · ISO 320":

```json
{"camera":"ILCE-6000","make":"SONY","lens":"E PZ 16-50mm F3.5-5.6 OSS",
 "taken":"2026:12:08 15:34:00","shutter":"1/80 s","aperture":"f/5.6",
 "iso":"ISO 320","focal":"50 mm","wb":"auto","flash":"fired"}
```

Every field is optional; anything the file does not carry is simply absent. (This
list was wrong in an earlier version of this document — it named `model`,
`exposure`, `fnumber` and `focal35`, which the endpoint has never returned.)

## `GET /api/log/client?m=<text>`

The page reporting on itself: `window.onerror` sends a browser-side fault here, and
it appears in the log as `client: error: TypeError: … (app.js:412)`. Without it a
JavaScript error on a stranger's phone is invisible from the camera — every
request is a 200 and the grid is simply empty.

Bounded at twenty lines per session, truncated to 300 characters, newlines
flattened. Past that: `429 enough client reports for this session`. It appends a
log line and nothing else; the card still has no write path.

## `GET /api/log?lines=<n>`

The last `n` lines (default 200, max 2000) of the same log that is appended to
`PHOTOXFR/LOG.TXT` on the card. This is the single most useful endpoint on the
camera: it is how the card walk, the joins, the battery and every keypress are
read back without a cable.

## `GET /api/shot`

A PNG of the camera's own activity (the LCD), rendered from the view tree. Added
for development, and it turned out to be the only way to see what the panel is
doing without a second person holding a phone. 640×480, ~26 KB.

## `GET /__dev/...` — development only

The simulator answers `/__dev/state`, `/__dev/scenario`, `/__dev/qr`. The camera
app answers `/__dev/state`, `/__dev/mode`, `/__dev/press`, `/__dev/status`,
`/__dev/debug`, `/__dev/threads`, `/__dev/crash` and `/__dev/wifi` **only while adb is enabled on the camera**, so a camera that is
being used for pictures never exposes them. They exist so LCD states can
be driven and photographed from a laptop instead of by pressing keys.

## The page's own assets

`GET /` and `GET /index.html` serve `index.html`; `GET /a/<name>` serves
`style.css`, `app.js` and anything else in the APK's `assets/`. `<name>` is
restricted to `[A-Za-z0-9._-]+` — no slashes, no percent-decoding games.

## Why it looks like Recipe Lab's protocol

It is not the same protocol, and it is deliberately simpler: no recipes, no
writes, one JSON listing instead of a versioned envelope. It does share the two
ideas worth sharing — serve the embedded previews, not the originals, and let
the phone decide what to pull. Recipe Lab's protocol 7 (documented in its
`docs/DEVELOPMENT.md`) is the reference to read if you want to extend this one
toward recipes and uploads.

## Versioning

`protocol: 1` is reported by `/api/info`. If a field is ever added, older clients
must be able to ignore it; if a field changes meaning, the protocol number goes
up and the page refuses a camera that reports a newer one.
