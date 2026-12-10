package phototransfer;

/** Range: bytes=… parsing, the way a browser's <img>/audio/video asks for it. */
public final class ByteRange {

    /** null when the header is absent or unusable (then answer 200 with everything). */
    public static ByteRange parse(String header, long total) {
        if (header == null) {
            return null;
        }
        String h = header.trim();
        if (!h.toLowerCase().startsWith("bytes=")) {
            return null;
        }
        h = h.substring(6).trim();
        if (h.indexOf(',') >= 0) {
            return null; // multi-range: not supported, answer 200
        }
        int dash = h.indexOf('-');
        if (dash < 0) {
            return null;
        }
        String a = h.substring(0, dash).trim();
        String b = h.substring(dash + 1).trim();
        long start;
        long end;
        try {
            if (a.length() == 0) {
                // bytes=-500 : last 500 bytes
                if (b.length() == 0) {
                    return null;
                }
                long want = Long.parseLong(b);
                if (want <= 0) {
                    return null;
                }
                start = total - want;
                if (start < 0) {
                    start = 0;
                }
                end = total - 1;
            } else {
                start = Long.parseLong(a);
                end = b.length() == 0 ? total - 1 : Long.parseLong(b);
            }
        } catch (NumberFormatException e) {
            return null;
        }
        if (start < 0 || end < 0) {
            return null;
        }
        if (start >= total) {
            // "bytes=999999999-" on an 8 MB file: answer 416, not the whole file
            return new ByteRange(total, total - 1);
        }
        if (start > end) {
            return null;
        }
        end = Math.min(end, total - 1);
        return new ByteRange(start, end);
    }

    public final long start;
    public final long end;

    public ByteRange(long start, long end) {
        this.start = start;
        this.end = end;
    }

    public long length() {
        return end - start + 1;
    }

    public boolean unsatisfiable(long total) {
        return start >= total || end < start;
    }

    public String contentRange(long total) {
        return "bytes " + start + "-" + end + "/" + total;
    }
}
