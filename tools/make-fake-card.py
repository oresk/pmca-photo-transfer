#!/usr/bin/env python3
"""Generate a fake α6000 memory card for the host simulator.

The point is not pretty pictures: it is a directory that is *shaped* like a real
card (DCF folders, MP_ROOT clips, PRIVATE trees that must be skipped) and whose
files carry the JPEG previews the camera app has to find without decoding:

  * 24 MP JPEGs, with an Exif IFD1 thumbnail (160x120)  -> /api/thumb
  * .ARW files (TIFF), with a 1616x1080 preview in IFD0 (or in a SubIFD, to
    exercise both code paths) plus the same 160x120 IFD1 thumbnail
  * XAVC S clips in PRIVATE/M4ROOT/CLIP with a THMBNL/*T01.JPG thumbnail
  * MP4-mode clips in MP_ROOT/100ANV01 with a .THM beside them
  * AVCHD .MTS clips with no thumbnail at all (the 404 path)
  * AVF_INFO / .thumbnails / dot-folders, which must never be listed

ARW files are padded sparsely to a realistic size, so a 25 MB RAW costs
almost no disk.

Usage:
  tools/make-fake-card.py --out cards/dev
  tools/make-fake-card.py --out cards/dev --photos 6 --raws 2 --clips 1
"""

import argparse
import os
import random
import shutil
import struct
import subprocess
import sys
import tempfile
from datetime import datetime, timedelta

from PIL import Image, ImageDraw, ImageFilter, ImageOps

# exiftool is not optional: it is what puts the Exif thumbnail, the orientation
# and the timestamps into the synthetic files, and the whole point of the card is
# that the app can find those without decoding anything.
if shutil.which("exiftool") is None:
    sys.stderr.write(
        "make-fake-card.py needs exiftool to write Exif into the synthetic files.\n"
        "  Debian/Ubuntu:  sudo apt install libimage-exiftool-perl\n"
        "  macOS:          brew install exiftool\n")
    raise SystemExit(1)

MAKE = "SONY"
MODEL = "ILCE-6000"

# palette seeds: (sky top, sky bottom, ground, accent)
PALETTES = [
    ((28, 52, 96), (126, 158, 196), (54, 66, 40), (250, 238, 210)),
    ((12, 16, 28), (86, 44, 66), (26, 24, 30), (255, 176, 96)),
    ((150, 176, 200), (226, 220, 206), (96, 104, 84), (250, 250, 240)),
    ((20, 66, 84), (110, 178, 176), (40, 60, 52), (240, 236, 220)),
    ((62, 40, 24), (206, 150, 92), (70, 52, 32), (255, 214, 160)),
]


def scene(w, h, palette, rng):
    """A procedural landscape, so every photo in the grid looks different."""
    top, bottom, ground, accent = palette
    img = Image.new("RGB", (1, h))
    px = img.load()
    for y in range(h):
        t = y / max(1, h - 1)
        px[0, y] = (
            int(top[0] + (bottom[0] - top[0]) * t),
            int(top[1] + (bottom[1] - top[1]) * t),
            int(top[2] + (bottom[2] - top[2]) * t),
        )
    img = img.resize((w, h), Image.BILINEAR)

    d = ImageDraw.Draw(img)
    horizon = int(h * rng.uniform(0.55, 0.72))
    # sun / moon
    cx, cy, r = rng.randint(int(w * 0.1), int(w * 0.9)), int(h * rng.uniform(0.15, 0.4)), int(h * 0.05)
    d.ellipse([cx - r, cy - r, cx + r, cy + r], fill=accent)
    # two ridges
    for depth in (0.0, 0.12):
        base = horizon + int(h * depth)
        pts = [(0, h)]
        x = 0
        y = base - int(h * rng.uniform(0.02, 0.09))
        while x < w:
            x += rng.randint(int(w * 0.05), int(w * 0.18))
            y = max(int(h * 0.3), min(h - 1, y + rng.randint(-int(h * 0.05), int(h * 0.05))))
            pts.append((min(x, w), y))
        pts.append((w, h))
        shade = ground if depth == 0.0 else tuple(int(c * 1.35) for c in ground)
        d.polygon(pts, fill=tuple(min(255, c) for c in shade))

    # real photos are ~5-9 MB at 24 MP; smooth gradients are not, so add grain
    grain = Image.effect_noise((w, h), 26).convert("L")
    img = Image.blend(img, Image.merge("RGB", (grain, grain, grain)), 0.30)
    detail = Image.effect_noise((w // 2, h // 2), 48).convert("L").resize((w, h), Image.NEAREST)
    return Image.blend(img, Image.merge("RGB", (detail, detail, detail)), 0.12)


def save_jpeg(img, path, quality, orientation, when):
    img.save(path, "JPEG", quality=quality, subsampling=2, optimize=False)
    exif = [
        "-overwrite_original",
        "-q", "-q",
        "-Make=" + MAKE,
        "-Model=" + MODEL,
        "-DateTimeOriginal=" + when.strftime("%Y:%m:%d %H:%M:%S"),
        "-CreateDate=" + when.strftime("%Y:%m:%d %H:%M:%S"),
        "-Orientation#=%d" % orientation,
        # the exposure facts the page shows under a photo. Without them /api/exif
        # had only make/model/date, so the tags the README promises were never
        # exercised by the checks or seen by anybody developing against this card.
        "-ExposureTime=1/80",
        "-FNumber=5.6",
        "-ISO=320",
        "-FocalLength=50",
        "-LensModel=E PZ 16-50mm F3.5-5.6 OSS",
    ]
    tmp = tempfile.NamedTemporaryFile(suffix=".jpg", delete=False)
    tmp.close()
    thumb = img.copy()
    thumb.thumbnail((160, 120), Image.LANCZOS)
    thumb.save(tmp.name, "JPEG", quality=70)
    exif.append("-ThumbnailImage<=" + tmp.name)
    try:
        subprocess.run(["exiftool"] + exif + [path], check=True,
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    finally:
        os.unlink(tmp.name)


# --- a minimal TIFF/ARW writer ------------------------------------------------
# Sony's .ARW is a TIFF whose IFD0 holds the full resolution "hero" JPEG preview
# (1616x1080 on the α6000) and whose IFD1 holds a 160x120 thumbnail. Variant 2
# puts the hero preview in a SubIFD instead, which the reader must also accept.

SHORT, LONG, ASCII, UNDEFINED = 3, 4, 2, 7


def build_arw(path, preview_jpeg, thumb_jpeg, orientation, when, size, subifd):
    entries = []          # (tag, type, count, payload bytes or value)
    blobs = []            # (label, bytes) written after the IFDs

    def ascii_(s):
        return s.encode("ascii") + b"\0"

    exif_ifd = [
        (36864, UNDEFINED, 4, b"0221"),
        (36867, ASCII, 0, ascii_(when.strftime("%Y:%m:%d %H:%M:%S"))),
        (37386, 5, 0, None),  # placeholder dropped below
    ]
    exif_ifd = [e for e in exif_ifd if e[3] is not None]

    # We lay out: header | IFD0 | IFD0 values | preview | [subIFD] | IFD1 | IFD1 values | thumb
    # then fix up offsets in a second pass.
    ifd0 = [
        (254, LONG, 1, 0),          # NewSubfileType
        (256, LONG, 1, 6000),       # ImageWidth
        (257, LONG, 1, 4000),       # ImageLength
        (258, SHORT, 3, (8, 8, 8)),
        (259, SHORT, 1, 6),         # Compression = JPEG
        (262, SHORT, 1, 6),         # PhotometricInterpretation = YCbCr
        (271, ASCII, 0, ascii_(MAKE)),
        (272, ASCII, 0, ascii_(MODEL)),
        (274, SHORT, 1, orientation),
        (277, SHORT, 1, 3),         # SamplesPerPixel
        (306, ASCII, 0, ascii_(when.strftime("%Y:%m:%d %H:%M:%S"))),
        (34665, LONG, 1, None),     # ExifIFD  (patched)
        (330, LONG, 1, None),       # SubIFDs  (patched) - only when subifd
        (513, LONG, 1, None),       # JpegIFOffset (patched)
        (514, LONG, 1, len(preview_jpeg)),
    ]
    if not subifd:
        ifd0 = [e for e in ifd0 if e[0] != 330]
    ifd1 = [
        (259, SHORT, 1, 6),
        (274, SHORT, 1, orientation),
        (513, LONG, 1, None),
        (514, LONG, 1, len(thumb_jpeg)),
    ]

    def size_of(t, count):
        return count * {SHORT: 2, LONG: 4, ASCII: 1, UNDEFINED: 1}[t]

    def ifd_size(entries):
        return 2 + 12 * len(entries) + 4

    out = bytearray()

    def collect(entries, data_base):
        """Return (packed entries, extra payload) with offsets relative to data_base."""
        packed = bytearray()
        extra = bytearray()
        payload_at = {}

        # strings and multi-value arrays go after the entry table
        table_end = ifd_size(entries)
        for tag, t, count, val in entries:
            if isinstance(val, bytes) or isinstance(val, tuple):
                payload_at[tag] = table_end + len(extra)
                extra += val if isinstance(val, bytes) else struct.pack("<" + "H" * len(val), *val)
        for tag, t, count, val in entries:
            if val is None:
                packed += struct.pack("<HHII", tag, t, 1, 0)
            elif tag in payload_at:
                packed += struct.pack("<HHII", tag, t, len(val) if isinstance(val, bytes) else len(val),
                                      data_base + payload_at[tag])
            elif t == SHORT:
                packed += struct.pack("<HHIHH", tag, t, 1, val, 0)
            else:
                packed += struct.pack("<HHII", tag, t, 1, val)
        return packed, extra

    # Pass 1: sizes. Pass 2: real offsets. Values are small, so we can compute.
    def layout(preview_off, thumb_off, exif_off, sub_off, next_ifd_off):
        e0 = [list(e) for e in ifd0]
        for e in e0:
            if e[0] == 34665:
                e[3] = exif_off
            if e[0] == 330:
                e[3] = sub_off
            if e[0] == 513:
                e[3] = preview_off
        e1 = [list(e) for e in ifd1]
        for e in e1:
            if e[0] == 513:
                e[3] = thumb_off
        return e0, e1

    header = 8
    # dry run with zero offsets to learn the sizes
    e0, e1 = layout(0, 0, 0, 0, 0)
    p0, x0 = collect(e0, 0)
    exif_entries = [list(e) for e in exif_ifd]
    pe, xe = collect(exif_entries, 0)
    p1, x1 = collect(e1, 0)

    off_ifd0 = header
    off_ifd0_extra = off_ifd0 + ifd_size(e0)
    off_exif = off_ifd0_extra + len(x0)
    off_exif_extra = off_exif + ifd_size(exif_entries)
    off_preview = off_exif_extra + len(xe)
    off_sub = off_preview + len(preview_jpeg)
    sub_entries = [
        (254, LONG, 1, 1),
        (256, LONG, 1, 1616),
        (257, LONG, 1, 1080),
        (259, SHORT, 1, 6),
        (513, LONG, 1, None),
        (514, LONG, 1, len(preview_jpeg)),
    ]
    off_ifd1 = off_sub + (ifd_size(sub_entries) if subifd else 0)
    off_ifd1_extra = off_ifd1 + ifd_size(e1)
    off_thumb = off_ifd1_extra + len(x1)

    if not subifd:
        off_sub = 0

    # payload offsets are relative to the IFD itself, so pass the IFD start
    e0, e1 = layout(off_preview, off_thumb, off_exif, off_sub, off_ifd1)
    p0, x0 = collect(e0, off_ifd0)
    ps, xs = collect(sub_entries, off_sub)
    p1, x1 = collect(e1, off_ifd1)
    pe, xe = collect(exif_entries, off_exif)

    out += b"II*\0" + struct.pack("<I", off_ifd0)
    assert len(out) == off_ifd0
    out += struct.pack("<H", len(e0)) + p0 + struct.pack("<I", off_ifd1) + x0
    assert len(out) == off_exif, (len(out), off_exif)
    out += struct.pack("<H", len(exif_entries)) + pe + struct.pack("<I", 0) + xe
    assert len(out) == off_preview, (len(out), off_preview)
    out += preview_jpeg
    if subifd:
        out += struct.pack("<H", len(sub_entries)) + ps + struct.pack("<I", 0) + xs
    assert len(out) == off_ifd1, (len(out), off_ifd1)
    out += struct.pack("<H", len(e1)) + p1 + struct.pack("<I", 0) + x1
    assert len(out) == off_thumb, (len(out), off_thumb)
    out += thumb_jpeg

    with open(path, "wb") as f:
        f.write(out)
        if size and size > len(out):
            f.truncate(size)   # sparse: costs no disk


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default="cards/dev")
    ap.add_argument("--photos", type=int, default=9, help="24 MP JPEGs")
    ap.add_argument("--raws", type=int, default=3, help="ARW files")
    ap.add_argument("--clips", type=int, default=2, help="MP4 clips")
    ap.add_argument("--raw-size-mb", type=int, default=25, help="apparent ARW size (sparse)")
    ap.add_argument("--clip-size-mb", type=int, default=48, help="apparent clip size (sparse)")
    ap.add_argument("--seed", type=int, default=7)
    ap.add_argument("--clean", action="store_true", help="delete --out first")
    args = ap.parse_args()

    rng = random.Random(args.seed)
    root = args.out
    if args.clean and os.path.isdir(root):
        shutil.rmtree(root)
    for d in ("DCIM/100MSDCF", "DCIM/101MSDCF", "MP_ROOT/100ANV01",
              "PRIVATE/M4ROOT/CLIP", "PRIVATE/M4ROOT/THMBNL",
              "PRIVATE/AVCHD/BDMV/STREAM", "AVF_INFO", "DCIM/.thumbnails"):
        os.makedirs(os.path.join(root, d), exist_ok=True)

    # "now" is the newest shot; earlier files are spread over the last few days
    newest = datetime.now().replace(second=0, microsecond=0) - timedelta(minutes=25)
    n = 0
    bases = [scene(6000, 4000, PALETTES[i % len(PALETTES)], rng)
             for i in range(min(3, max(1, args.photos)))]
    master = bases[0]

    def touch(path, when):
        ts = when.timestamp()
        os.utime(path, (ts, ts))

    # --- JPEGs ---------------------------------------------------------------
    for i in range(args.photos):
        n += 1
        when = newest - timedelta(hours=3 * i + rng.randint(0, 40), minutes=rng.randint(0, 59))
        folder = "DCIM/100MSDCF" if i < (args.photos + 1) // 2 else "DCIM/101MSDCF"
        img = bases[i % len(bases)]
        if i >= len(bases):
            img = ImageOps.mirror(img) if (i // len(bases)) % 2 else ImageOps.flip(img)
        orientation = 6 if i % 4 == 2 else 1
        path = os.path.join(root, folder, "DSC%05d.JPG" % (100 + n))
        save_jpeg(img, path, 90, orientation, when)
        touch(path, when)
        print("  %-38s %6.1f MB  orient=%d" % (folder + "/" + os.path.basename(path),
                                              os.path.getsize(path) / 1e6, orientation))
        if i == 0:
            master = img

    # --- ARWs (hero preview + thumbnail) ------------------------------------
    for i in range(args.raws):
        n += 1
        when = newest - timedelta(hours=2 * i + 5, minutes=rng.randint(0, 59))
        folder = "DCIM/100MSDCF" if i % 2 == 0 else "DCIM/101MSDCF"
        img = master if i % 2 == 0 else scene(6000, 4000, PALETTES[(i + 2) % len(PALETTES)], rng)
        hero = img.copy()
        hero.thumbnail((1616, 1080), Image.LANCZOS)
        thumb = img.copy()
        thumb.thumbnail((160, 120), Image.LANCZOS)
        with tempfile.TemporaryDirectory() as td:
            hp, tp = os.path.join(td, "h.jpg"), os.path.join(td, "t.jpg")
            hero.save(hp, "JPEG", quality=86)
            thumb.save(tp, "JPEG", quality=70)
            preview_jpeg = open(hp, "rb").read()
            thumb_jpeg = open(tp, "rb").read()
        orientation = 8 if i == 1 else 1
        path = os.path.join(root, folder, "DSC%05d.ARW" % (100 + n))
        build_arw(path, preview_jpeg, thumb_jpeg, orientation, when,
                  args.raw_size_mb * 1024 * 1024, subifd=(i == 1))
        touch(path, when)
        print("  %-38s %6.1f MB  orient=%d  %s" % (
            folder + "/" + os.path.basename(path), os.path.getsize(path) / 1e6, orientation,
            "SubIFD preview" if i == 1 else "IFD0 preview"))

    # --- one RAW+JPEG pair, the way a RAW+JPEG shooter's card really looks ---
    when = newest - timedelta(hours=30)
    pair = "DSC00150"
    img = bases[0]
    folder = os.path.join(root, "DCIM/100MSDCF")
    save_jpeg(img, os.path.join(folder, pair + ".JPG"), 90, 1, when)
    touch(os.path.join(folder, pair + ".JPG"), when)
    hero = img.copy(); hero.thumbnail((1616, 1080), Image.LANCZOS)
    thumb = img.copy(); thumb.thumbnail((160, 120), Image.LANCZOS)
    with tempfile.TemporaryDirectory() as td:
        hp, tp = os.path.join(td, "h.jpg"), os.path.join(td, "t.jpg")
        hero.save(hp, "JPEG", quality=86)
        thumb.save(tp, "JPEG", quality=70)
        build_arw(os.path.join(folder, pair + ".ARW"),
                  open(hp, "rb").read(), open(tp, "rb").read(), 1, when,
                  args.raw_size_mb * 1024 * 1024, subifd=False)
    touch(os.path.join(folder, pair + ".ARW"), when)
    print("  %-38s %6.1f MB  + %s.ARW (a RAW+JPEG pair)" % (
        "DCIM/100MSDCF/" + pair + ".JPG",
        os.path.getsize(os.path.join(folder, pair + ".JPG")) / 1e6, pair))

    # --- XAVC S clips (+ THMBNL thumbnail) -----------------------------------
    for i in range(args.clips):
        when = newest - timedelta(hours=6 * i + 2)
        clip = "C%04d" % (i + 1)
        path = os.path.join(root, "PRIVATE/M4ROOT/CLIP", clip + ".MP4")
        with open(path, "wb") as f:
            f.write(b"\0\0\0\x18ftypmp42\0\0\0\0mp42isom")
            f.truncate(args.clip_size_mb * 1024 * 1024)
        touch(path, when)
        thm = os.path.join(root, "PRIVATE/M4ROOT/THMBNL", clip + "T01.JPG")
        img = scene(1920, 1080, PALETTES[(i + 3) % len(PALETTES)], rng)
        img.save(thm, "JPEG", quality=80)
        touch(thm, when)
        print("  %-38s %6.1f MB  (THMBNL thumb)" % ("PRIVATE/M4ROOT/CLIP/" + clip + ".MP4",
                                                   os.path.getsize(path) / 1e6))

    # --- MP4-mode clip with a .THM beside it --------------------------------
    when = newest - timedelta(days=1, hours=1)
    mp4 = os.path.join(root, "MP_ROOT/100ANV01/MAH08276.MP4")
    with open(mp4, "wb") as f:
        f.write(b"\0\0\0\x18ftypmp42\0\0\0\0mp42isom")
        f.truncate(18 * 1024 * 1024)
    touch(mp4, when)
    thm = os.path.join(root, "MP_ROOT/100ANV01/MAH08276.THM")
    scene(640, 480, PALETTES[1], rng).save(thm, "JPEG", quality=75)
    touch(thm, when)
    print("  %-38s %6.1f MB  (beside .THM)" % ("MP_ROOT/100ANV01/MAH08276.MP4",
                                               os.path.getsize(mp4) / 1e6))

    # --- AVCHD clip: no thumbnail anywhere (the 404 path) -------------------
    when = newest - timedelta(days=2)
    mts = os.path.join(root, "PRIVATE/AVCHD/BDMV/STREAM/00002.MTS")
    with open(mts, "wb") as f:
        f.write(b"\x00" * 192)
        f.truncate(24 * 1024 * 1024)
    touch(mts, when)
    print("  %-38s %6.1f MB  (no thumbnail)" % ("PRIVATE/AVCHD/BDMV/STREAM/00002.MTS",
                                                os.path.getsize(mts) / 1e6))

    # --- decoys that must never be listed ----------------------------------
    for decoy in ("AVF_INFO/AVF1.BIN", "DCIM/.thumbnails/t001.jpg", "PRIVATE/M4ROOT/CLIP/NOTACLIP.DAT"):
        p = os.path.join(root, decoy)
        with open(p, "wb") as f:
            f.write(b"decoy")
        print("  %-38s (must be skipped)" % decoy)

    print("\ncard: %s (%d files)" % (root, sum(len(f) for _, _, f in os.walk(root))))


if __name__ == "__main__":
    sys.exit(main())
