package phototransfer;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;

/**
 * A very small, read-only TIFF reader: enough to find the JPEG previews Sony
 * stores inside a .ARW (and inside a .JPG's Exif block) without decoding
 * anything.
 *
 * The card is reached through a FUSE layer on the camera, where every open and
 * every seek costs real milliseconds — a 160x120 thumbnail used to take a
 * second. So the first 256 KB of the file is read once into memory and all the
 * IFD walking happens there; the file is only touched again for a blob that
 * lives outside that window.
 */
final class Tiff {

    private static final int WINDOW = 64 * 1024;   // IFDs and a JPEG's Exif live here

    private final RandomAccessFile raf;
    private final long base;        // where the TIFF header sits in the file
    private final long fileLength;
    private final boolean littleEndian;
    private final long ifd0;
    private final byte[] window;    // file bytes [0, window.length)

    private Tiff(RandomAccessFile raf, long base, long fileLength, boolean littleEndian,
                 long ifd0, byte[] window) {
        this.raf = raf;
        this.base = base;
        this.fileLength = fileLength;
        this.littleEndian = littleEndian;
        this.ifd0 = ifd0;
        this.window = window;
    }

    /** Opens the TIFF whose header sits at {@code base} bytes into the file. */
    static Tiff open(File f, long base) throws IOException {
        RandomAccessFile raf = new RandomAccessFile(f, "r");
        try {
            return open(raf, base);
        } catch (IOException e) {
            raf.close();
            throw e;
        }
    }

    /** Same, on a file the caller already has open (and will close). */
    static Tiff open(RandomAccessFile raf, long base) throws IOException {
        long len = raf.length();
        if (base < 0 || base + 8 > len) {
            throw new IOException("no TIFF header");
        }
        int want = (int) Math.min(len, WINDOW);
        byte[] window = new byte[want];
        raf.seek(0);
        raf.readFully(window);

        int at = (int) base;
        if ((window[at] == 'I' && window[at + 1] == 'I')) {
            // little endian
        } else if ((window[at] == 'M' && window[at + 1] == 'M')) {
            // big endian
        } else {
            throw new IOException("not a TIFF");
        }
        boolean le = window[at] == 'I';
        int magic = le
                ? ((window[at + 2] & 0xff) | ((window[at + 3] & 0xff) << 8))
                : (((window[at + 2] & 0xff) << 8) | (window[at + 3] & 0xff));
        if (magic != 42) {
            throw new IOException("bad TIFF magic " + magic);
        }
        long ifd0 = le
                ? ((window[at + 4] & 0xffL) | ((window[at + 5] & 0xffL) << 8)
                   | ((window[at + 6] & 0xffL) << 16) | ((window[at + 7] & 0xffL) << 24))
                : (((window[at + 4] & 0xffL) << 24) | ((window[at + 5] & 0xffL) << 16)
                   | ((window[at + 6] & 0xffL) << 8) | (window[at + 7] & 0xffL));
        return new Tiff(raf, base, len, le, ifd0, window);
    }

    void close() {
        try {
            raf.close();
        } catch (IOException e) {
            // ignore
        }
    }

    long fileLength() {
        return fileLength;
    }

    boolean isLittleEndian() {
        return littleEndian;
    }

    /** Entries of the main IFD, as {tag, type, count, value} quadruples. */
    long[] ifd0Entries() throws IOException {
        return ifd(ifd0);
    }

    /** Offset of the next IFD, or 0. */
    long nextIfd(long[] entries, long ifdOffset) throws IOException {
        long at = base + ifdOffset + 2 + entries.length / 4 * 12;
        byte[] b = readAt(at, 4);
        return b == null ? 0 : u32(b, 0);
    }

    /** Offset of the IFD the entries came from; callers pass it back for nextIfd(). */
    long ifd0Offset() {
        return ifd0;
    }

    long[] ifd(long offset) throws IOException {
        if (offset <= 0) {
            return new long[0];
        }
        byte[] head = readAt(base + offset, 2);
        if (head == null) {
            return new long[0];
        }
        int count = (int) u16(head, 0);
        if (count <= 0 || count > 512) {
            return new long[0];
        }
        byte[] raw = readAt(base + offset + 2, count * 12);
        if (raw == null) {
            return new long[0];
        }
        long[] out = new long[count * 4];
        for (int i = 0; i < count; i++) {
            int p = i * 12;
            out[i * 4] = u16(raw, p);
            out[i * 4 + 1] = u16(raw, p + 2);
            out[i * 4 + 2] = u32(raw, p + 4);
            out[i * 4 + 3] = u32(raw, p + 8);
        }
        return out;
    }

    /** The single value of a tag (works for SHORT inline and for LONG). */
    static long value(long[] entries, long tag) {
        for (int i = 0; i + 3 < entries.length; i += 4) {
            if (entries[i] == tag) {
                return entries[i + 3];
            }
        }
        return -1;
    }

    /**
     * A SHORT value stored inline: the low two bytes of the value field, in this
     * TIFF's byte order (our caller reads them little-endian, so the value must
     * be assembled the same way it was stored).
     */
    long shortValue(long[] entries, long tag) {
        for (int i = 0; i + 3 < entries.length; i += 4) {
            if (entries[i] == tag) {
                long v = entries[i + 3];
                return littleEndian ? (v & 0xffff) : ((v >>> 16) & 0xffff);
            }
        }
        return -1;
    }

    /** Array of LONG/SHORT values (SubIFDs, BitsPerSample). */
    long[] values(long[] entries, long tag) throws IOException {
        for (int i = 0; i + 3 < entries.length; i += 4) {
            if (entries[i] == tag) {
                long type = entries[i + 1];
                long count = entries[i + 2];
                long valueOrOffset = entries[i + 3];
                if (count <= 0 || count > 64) {
                    return new long[0];
                }
                int size = (type == 3) ? 2 : 4;
                long total = size * count;
                if (total <= 4) {
                    return new long[] {valueOrOffset}; // stored inline
                }
                byte[] raw = readAt(base + valueOrOffset, (int) total);
                if (raw == null) {
                    return new long[0];
                }
                long[] out = new long[(int) count];
                for (int k = 0; k < count; k++) {
                    out[k] = (size == 2) ? u16(raw, k * 2) : u32(raw, k * 4);
                }
                return out;
            }
        }
        return new long[0];
    }

    /** RATIONAL (type 5) or SRATIONAL (type 10) as a number. NaN when absent. */
    double rational(long[] entries, long tag) throws IOException {
        for (int i = 0; i + 3 < entries.length; i += 4) {
            if (entries[i] == tag) {
                long type = entries[i + 1];
                if (type != 5 && type != 10) {
                    return Double.NaN;
                }
                byte[] raw = readAt(base + entries[i + 3], 8);
                if (raw == null) {
                    return Double.NaN;
                }
                long num = u32(raw, 0);
                long den = u32(raw, 4);
                if (type == 10) {   // signed
                    num = (int) num;
                    den = (int) den;
                }
                return den == 0 ? Double.NaN : ((double) num) / den;
            }
        }
        return Double.NaN;
    }

    /** ASCII value trimmed at the first NUL. Null when absent. */
    String ascii(long[] entries, long tag) throws IOException {
        for (int i = 0; i + 3 < entries.length; i += 4) {
            if (entries[i] == tag) {
                long type = entries[i + 1];
                long count = entries[i + 2];
                if (type != 2 || count <= 0 || count > 256) {
                    return null;
                }
                byte[] raw;
                if (count <= 4) {
                    // stored inline in the entry's value field: unpack it back to bytes
                    raw = new byte[(int) count];
                    long v = entries[i + 3];
                    for (int k = 0; k < count; k++) {
                        int shift = littleEndian ? (8 * k) : (8 * (3 - k));
                        raw[k] = (byte) ((v >>> shift) & 0xff);
                    }
                } else {
                    raw = readAt(base + entries[i + 3], (int) count);
                }
                if (raw == null) {
                    return null;
                }
                int end = 0;
                while (end < raw.length && raw[end] != 0) {
                    end++;
                }
                return new String(raw, 0, end, "UTF-8").trim();
            }
        }
        return null;
    }

    /** Raw bytes at an absolute file offset. */
    byte[] readAt(long offset, int length) throws IOException {
        if (length <= 0 || offset < 0 || offset + length > fileLength) {
            return null;
        }
        if (offset + length <= window.length) {
            byte[] out = new byte[length];
            System.arraycopy(window, (int) offset, out, 0, length);
            return out;
        }
        byte[] out = new byte[length];
        raf.seek(offset);
        raf.readFully(out);
        return out;
    }

    /** Raw bytes at an offset relative to the TIFF header. */
    byte[] bytes(long relativeOffset, int length) throws IOException {
        return readAt(base + relativeOffset, length);
    }

    // --- primitives ---------------------------------------------------------

    private long u16(byte[] b, int p) {
        int x = b[p] & 0xff;
        int y = b[p + 1] & 0xff;
        return littleEndian ? (x | (y << 8)) : ((x << 8) | y);
    }

    private long u32(byte[] b, int p) {
        long x = b[p] & 0xffL;
        long y = b[p + 1] & 0xffL;
        long z = b[p + 2] & 0xffL;
        long w = b[p + 3] & 0xffL;
        return littleEndian
                ? (x | (y << 8) | (z << 16) | (w << 24))
                : ((x << 24) | (y << 16) | (z << 8) | w);
    }
}
