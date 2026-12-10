package phototransfer;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.List;

/**
 * Finds the JPEG the camera already embedded in a file, without decoding
 * anything. This is the trick that makes browsing a 25 MB RAW card feel instant
 * on a 1 MB/s link: the grid uses the 160x120 IFD1 thumbnail, the viewer uses
 * the 1616x1080 preview next to it, and only "download original" moves the RAW.
 *
 * On the alpha6000 (measured on a real card):
 *   .JPG  IFD1 holds a 160x120 thumbnail; the file itself is the full image
 *   .ARW  IFD0 holds a ~1616x1080 preview, IFD1 the same 160x120 one
 *   .MP4  the preview lives in PRIVATE/M4ROOT/THMBNL (mapped here)
 *   .MTS  no preview anywhere on the card
 *
 * Orientation: the extracted bytes carry no Exif of their own (they are bare
 * JPEG streams lifted out of a TIFF), so the orientation tag is written back
 * into the response as a 34-byte APP1 segment. Browsers then rotate the image
 * themselves — the same way they do for a JPEG straight off the card — which
 * keeps the phone side from having to know about Exif at all.
 */
public final class Preview {

    public final byte[] data;      // null if the answer is a whole file
    public final File file;        // null if the answer is data
    public final int orientation;  // Exif 0x0112, 1 when absent
    public final String contentType;

    private Preview(byte[] data, File file, int orientation, String contentType) {
        this.data = data;
        this.file = file;
        this.orientation = orientation;
        this.contentType = contentType;
    }

    public long length() {
        return file != null ? file.length() : data.length;
    }

    /**
     * @param large true for the biggest preview available (the viewer),
     *              false for the little one (the grid)
     */
    /**
     * @param size "small" (160x120, the grid), "mid" (the ~1616x1080 preview the
     *             camera writes next to the photo, the viewer) or "large" (the
     *             file itself, for downloading)
     */
    public static Preview of(File f, String kind, String size) throws IOException, HttpException {
        if ("jpg".equals(kind)) {
            RandomAccessFile raf = new RandomAccessFile(f, "r");
            try {
                long base = findExif(raf);
                Tiff tiff = null;
                int orientation = 1;
                if (base >= 0) {
                    try {
                        tiff = Tiff.open(raf, base);
                        orientation = orientationOf(tiff);
                    } catch (IOException e) {
                        tiff = null;
                    }
                }
                try {
                    if ("large".equals(size)) {
                        // the file itself: real colours, its own Exif, and it is
                        // what gets shared
                        return new Preview(null, f, orientation, "image/jpeg");
                    }
                    if ("mid".equals(size)) {
                        // Sony stores a 1616x1080 copy in the MPF block, ~8x
                        // smaller than the file and plenty for a phone screen
                        byte[] mid = mpfImage(f);
                        if (mid != null) {
                            return new Preview(withOrientation(mid, orientation), null,
                                    orientation, "image/jpeg");
                        }
                        return new Preview(null, f, orientation, "image/jpeg");
                    }
                    if (tiff == null) {
                        throw HttpException.notFound("no thumbnail");
                    }
                    Candidate c = thumbnail(tiff);
                    if (c == null) {
                        throw HttpException.notFound("no thumbnail");
                    }
                    return new Preview(withOrientation(c.data, orientation), null,
                            orientation, "image/jpeg");
                } finally {
                    if (tiff != null) {
                        tiff.close();
                    }
                }
            } finally {
                closeQuietly(raf);
            }
        }

        if ("arw".equals(kind)) {
            Tiff tiff = Tiff.open(f, 0);
            try {
                int orientation = orientationOf(tiff);
                List<Candidate> all = candidates(tiff);
                Candidate pick = "small".equals(size) ? smallest(all) : biggest(all);
                if (pick == null) {
                    throw HttpException.notFound("no preview: no JPEG in this RAW"
                            + " (IFD0 and its SubIFDs are empty)");
                }
                return new Preview(withOrientation(pick.data, orientation), null,
                        orientation, "image/jpeg");
            } finally {
                tiff.close();
            }
        }

        if ("mp4".equals(kind) || "mts".equals(kind)) {
            File thumb = clipThumbnail(f);
            if (thumb == null || !thumb.isFile()) {
                throw HttpException.notFound("no preview: the clip has no thumbnail"
                        + " beside it on the card");
            }
            byte[] bytes = Router.readAll(thumb, 4 * 1024 * 1024);
            return new Preview(bytes, null, 1, "image/jpeg");
        }

        throw HttpException.notFound("no preview");
    }

    /**
     * Where the card keeps a clip's thumbnail:
     *   PRIVATE/M4ROOT/CLIP/C0001.MP4  ->  PRIVATE/M4ROOT/THMBNL/C0001T01.JPG
     *   MP_ROOT/100ANV01/MAH08276.MP4  ->  MP_ROOT/100ANV01/MAH08276.THM
     * AVCHD (.MTS) keeps none at all.
     */
    public static File clipThumbnail(File clip) {
        String name = clip.getName();
        String lower = name.toLowerCase();
        if (!lower.endsWith(".mp4")) {
            return null;
        }
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        File dir = clip.getParentFile();
        if (dir == null) {
            return null;
        }
        File m4root = dir.getParentFile();
        if ("CLIP".equalsIgnoreCase(dir.getName()) && m4root != null
                && "M4ROOT".equalsIgnoreCase(m4root.getName())) {
            return new File(new File(m4root, "THMBNL"), stem + "T01.JPG");
        }
        return new File(dir, stem + ".THM");
    }

    // --- orientation injection ----------------------------------------------

    /**
     * Inserts a minimal Exif APP1 carrying nothing but the orientation tag, so a
     * browser rotates the picture exactly as it would a JPEG off the card.
     * 34 bytes: marker, length, "Exif\0\0", TIFF header, one IFD0 entry, no IFD1.
     */
    static byte[] withOrientation(byte[] jpeg, int o) {
        if (o <= 1 || o > 8 || !isJpeg(jpeg)) {
            return jpeg;
        }
        byte[] app1 = new byte[] {
                (byte) 0xff, (byte) 0xe1,               // APP1
                0x00, 0x22,                             // length 34
                'E', 'x', 'i', 'f', 0, 0,               // Exif\0\0
                'I', 'I', 42, 0, 8, 0, 0, 0,            // TIFF header, IFD0 at 8
                1, 0,                                   // one entry
                0x12, 0x01,                             // tag 0x0112 (orientation)
                3, 0,                                   // SHORT
                1, 0, 0, 0,                             // count 1
                (byte) o, 0, 0, 0,                      // the value
                0, 0, 0, 0                              // no next IFD
        };
        byte[] out = new byte[jpeg.length + app1.length];
        out[0] = jpeg[0];
        out[1] = jpeg[1];
        System.arraycopy(app1, 0, out, 2, app1.length);
        System.arraycopy(jpeg, 2, out, 2 + app1.length, jpeg.length - 2);
        return out;
    }

    /** The Exif orientation of a still, read from its header only. 1 for clips. */
    public static int orientationOf(File f, String kind) {
        if (!"jpg".equals(kind) && !"arw".equals(kind)) {
            return 1;
        }
        RandomAccessFile raf = null;
        Tiff tiff = null;
        try {
            if ("jpg".equals(kind)) {
                raf = new RandomAccessFile(f, "r");
                long base = findExif(raf);
                if (base < 0) {
                    return 1;
                }
                tiff = Tiff.open(raf, base);
            } else {
                tiff = Tiff.open(f, 0);
            }
            return orientationOf(tiff);
        } catch (Exception e) {
            return 1;
        } finally {
            if (tiff != null) {
                tiff.close();
            } else {
                closeQuietly(raf);
            }
        }
    }

    static int orientationOf(Tiff tiff) throws IOException {
        if (tiff == null) {
            return 1;
        }
        long v = tiff.shortValue(tiff.ifd0Entries(), 0x0112);
        return (v >= 1 && v <= 8) ? (int) v : 1;
    }

    // --- candidates ---------------------------------------------------------

    private static final class Candidate {
        final byte[] data;
        final long pixels;

        Candidate(byte[] data, long pixels) {
            this.data = data;
            this.pixels = pixels;
        }
    }

    private static Candidate biggest(List<Candidate> all) {
        Candidate best = null;
        for (int i = 0; i < all.size(); i++) {
            Candidate c = all.get(i);
            if (best == null || c.pixels > best.pixels
                    || (c.pixels == best.pixels && c.data.length > best.data.length)) {
                best = c;
            }
        }
        return best;
    }

    private static Candidate smallest(List<Candidate> all) {
        Candidate best = null;
        for (int i = 0; i < all.size(); i++) {
            Candidate c = all.get(i);
            if (best == null || c.pixels < best.pixels
                    || (c.pixels == best.pixels && c.data.length < best.data.length)) {
                best = c;
            }
        }
        return best;
    }

    /** Every embedded JPEG in a TIFF: IFD0, its SubIFDs, and IFD1. */
    private static List<Candidate> candidates(Tiff tiff) throws IOException {
        List<Candidate> out = new ArrayList<Candidate>();
        long[] ifd0 = tiff.ifd0Entries();
        addCandidate(tiff, ifd0, out);

        long[] subs = tiff.values(ifd0, 0x014a); // SubIFDs
        for (int i = 0; i < subs.length; i++) {
            addCandidate(tiff, tiff.ifd(subs[i]), out);
        }

        long next = tiff.nextIfd(ifd0, tiff.ifd0Offset());
        int guard = 0;
        while (next > 0 && guard++ < 8) {
            long[] ifd = tiff.ifd(next);
            if (ifd.length == 0) {
                break;
            }
            addCandidate(tiff, ifd, out);
            next = tiff.nextIfd(ifd, next);
        }
        return out;
    }

    private static void addCandidate(Tiff tiff, long[] ifd, List<Candidate> out) throws IOException {
        if (ifd.length == 0) {
            return;
        }
        long offset = Tiff.value(ifd, 0x0201); // JpegIFOffset
        long length = Tiff.value(ifd, 0x0202); // JpegIFLength
        if (offset <= 0 || length <= 0 || length > 8L * 1024 * 1024) {
            return;
        }
        byte[] data = tiff.bytes(offset, (int) length);
        if (!looksLikeJpeg(data)) {
            return;
        }
        long w = Tiff.value(ifd, 0x0100);
        long h = Tiff.value(ifd, 0x0101);
        long pixels = (w > 0 && h > 0) ? w * h : data.length;
        out.add(new Candidate(data, pixels));
    }

    /** The 160x120 IFD1 thumbnail. */
    private static Candidate thumbnail(Tiff tiff) throws IOException {
        long[] ifd0 = tiff.ifd0Entries();
        long next = tiff.nextIfd(ifd0, tiff.ifd0Offset());
        List<Candidate> all = new ArrayList<Candidate>();
        int guard = 0;
        while (next > 0 && guard++ < 4) {
            long[] ifd = tiff.ifd(next);
            if (ifd.length == 0) {
                break;
            }
            addCandidate(tiff, ifd, all);
            next = tiff.nextIfd(ifd, next);
        }
        return smallest(all);
    }

    // --- Exif in a JPEG -----------------------------------------------------

    /** Offset of the TIFF header inside the JPEG's APP1 Exif segment, or -1. */
    static long findExif(File f) throws IOException {
        RandomAccessFile raf = new RandomAccessFile(f, "r");
        try {
            return findExif(raf);
        } finally {
            closeQuietly(raf);
        }
    }

    static long findExif(RandomAccessFile raf) throws IOException {
        int want = (int) Math.min(raf.length(), 256 * 1024);
        byte[] head = new byte[want];
        raf.seek(0);
        raf.readFully(head);
        if (!isJpeg(head)) {
            return -1;
        }
        int p = 2;
        while (p + 4 <= head.length) {
            if ((head[p] & 0xff) != 0xff) {
                return -1;
            }
            while (p < head.length && (head[p] & 0xff) == 0xff) {
                p++; // fill bytes
            }
            if (p >= head.length) {
                return -1;
            }
            int marker = head[p] & 0xff;
            p++;
            if (marker == 0xda || marker == 0xd9) {
                return -1; // start of scan / end of image: no Exif in this file
            }
            if (marker == 0x01 || (marker >= 0xd0 && marker <= 0xd8)) {
                continue; // standalone markers
            }
            if (p + 2 > head.length) {
                return -1;
            }
            int segLen = ((head[p] & 0xff) << 8) | (head[p + 1] & 0xff);
            if (segLen < 2) {
                return -1;
            }
            // An APP1 is only Exif if it says so: Sony JPEGs also carry an APP2
            // "MPF" block with a second copy of the preview.
            if (marker == 0xe1 && p + 8 <= head.length
                    && head[p + 2] == 'E' && head[p + 3] == 'x'
                    && head[p + 4] == 'i' && head[p + 5] == 'f'
                    && head[p + 6] == 0 && head[p + 7] == 0) {
                return p + 2 + 6;
            }
            p += segLen;
        }
        return -1;
    }

    /**
     * A Sony JPEG carries a second, smaller copy of the same shot in an APP2
     * "MPF" block — the camera writes it for instant review, and on this body it
     * is 1616x1080 at about 1.2 MB. That is what the viewer wants: eight times
     * less to move than the original, and enough pixels for any phone screen.
     */
    static byte[] mpfImage(File f) throws IOException {
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(f, "r");
            long length = raf.length();
            int want = (int) Math.min(length, 256 * 1024);
            byte[] head = new byte[want];
            raf.seek(0);
            raf.readFully(head);
            if (!isJpeg(head)) {
                return null;
            }
            int p = 2;
            long mpfBase = -1;
            while (p + 4 <= head.length) {
                if ((head[p] & 0xff) != 0xff) {
                    break;
                }
                while (p < head.length && (head[p] & 0xff) == 0xff) {
                    p++;
                }
                if (p >= head.length) {
                    break;
                }
                int marker = head[p] & 0xff;
                p++;
                if (marker == 0xda || marker == 0xd9) {
                    break;
                }
                if (marker == 0x01 || (marker >= 0xd0 && marker <= 0xd8)) {
                    continue;
                }
                if (p + 2 > head.length) {
                    break;
                }
                int segLen = ((head[p] & 0xff) << 8) | (head[p + 1] & 0xff);
                if (marker == 0xe2 && p + 8 <= head.length
                        && head[p + 2] == 'M' && head[p + 3] == 'P'
                        && head[p + 4] == 'F' && head[p + 5] == 0) {
                    mpfBase = p + 2 + 4;   // past "MPF\0"
                    break;
                }
                p += segLen;
            }
            if (mpfBase < 0) {
                return null;
            }
            Tiff mpf = Tiff.open(raf, mpfBase);
            try {
                long[] ifd = mpf.ifd0Entries();
                long entryOffset = Tiff.value(ifd, 0xb002);   // MP Entry
                long count = 0;
                for (int i = 0; i + 3 < ifd.length; i += 4) {
                    if (ifd[i] == 0xb002) {
                        count = ifd[i + 2];
                    }
                }
                if (entryOffset < 0 || count < 32) {          // first entry is the file itself
                    return null;
                }
                byte[] entries = mpf.readAt(mpfBase + entryOffset, (int) Math.min(count, 16 * 8));
                if (entries == null) {
                    return null;
                }
                boolean le = mpf.isLittleEndian();
                long bestSize = 0;
                long bestOffset = 0;
                for (int i = 1; i * 16 + 16 <= entries.length; i++) {
                    int at = i * 16;
                    long size = u32(entries, at + 4, le);
                    // offsets are counted from the start of the MPF TIFF header
                    long offset = mpfBase + u32(entries, at + 8, le);
                    if (size > bestSize && offset > mpfBase && offset + size <= length) {
                        bestSize = size;
                        bestOffset = offset;
                    }
                }
                if (bestSize < 4096 || bestSize > 8L * 1024 * 1024) {
                    return null;
                }
                raf.seek(bestOffset);
                byte[] out = new byte[(int) bestSize];
                raf.readFully(out);
                return looksLikeJpeg(out) ? out : null;
            } finally {
                mpf.close();
            }
        } catch (Exception e) {
            return null;   // an unusual file is not an error: fall back to the file
        } finally {
            if (raf != null) {
                try {
                    raf.close();
                } catch (IOException e) {
                    // ignore
                }
            }
        }
    }

    /** A 32-bit value in the given byte order. */
    private static long u32(byte[] b, int p, boolean littleEndian) {
        long x = b[p] & 0xffL;
        long y = b[p + 1] & 0xffL;
        long z = b[p + 2] & 0xffL;
        long w = b[p + 3] & 0xffL;
        return littleEndian ? (x | (y << 8) | (z << 16) | (w << 24))
                : ((x << 24) | (y << 16) | (z << 8) | w);
    }

    /** Cheap: does this start with a JPEG SOI marker? */
    static boolean isJpeg(byte[] b) {
        return b != null && b.length >= 2 && (b[0] & 0xff) == 0xff && (b[1] & 0xff) == 0xd8;
    }

    /**
     * Stricter, for blobs lifted out of a TIFF: SOI plus a start-of-frame marker
     * somewhere near the front. (Not used on whole camera files: Sony's Exif
     * block alone is ~50 KB, so the frame header sits far past any small window.)
     */
    static boolean looksLikeJpeg(byte[] b) {
        if (!isJpeg(b)) {
            return false;
        }
        int limit = Math.min(b.length - 1, 65536);
        for (int i = 2; i < limit; i++) {
            if ((b[i] & 0xff) == 0xff) {
                int m = b[i + 1] & 0xff;
                if (m >= 0xc0 && m <= 0xcf && m != 0xc4 && m != 0xc8 && m != 0xcc) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void closeQuietly(RandomAccessFile raf) {
        if (raf != null) {
            try {
                raf.close();
            } catch (IOException e) {
                // ignore
            }
        }
    }
}
