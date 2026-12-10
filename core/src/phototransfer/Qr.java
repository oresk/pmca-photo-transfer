package phototransfer;

/**
 * The one QR code the camera shows: enough for a phone to join its Wi-Fi.
 *
 * The payload is the format both the iOS Camera app and Android's QR scanner
 * already understand, so there is nothing to type:
 *
 *   WIFI:T:WPA;S:DIRECT-xxxx:ILCE-6000;P:12345678;;
 *
 * We keep the encoding here (not in the Android code) so the host harness can
 * render exactly the same code — which is how it gets tested without a camera.
 */
public final class Qr {

    private final boolean[][] modules; // [y][x], true = dark
    private final int size;

    private Qr(boolean[][] modules, int size) {
        this.modules = modules;
        this.size = size;
    }

    public static Qr of(String text) {
        io.nayuki.qrcodegen.QrCode code;
        try {
            code = io.nayuki.qrcodegen.QrCode.encodeText(text,
                    io.nayuki.qrcodegen.QrCode.Ecc.MEDIUM);
        } catch (io.nayuki.qrcodegen.DataTooLongException e) {
            throw new IllegalArgumentException("too long for a QR code: " + text, e);
        }
        int n = code.size;
        boolean[][] m = new boolean[n][n];
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                m[y][x] = code.getModule(x, y);
            }
        }
        return new Qr(m, n);
    }

    /** The Wi-Fi join code for a WPA group-owner network. */
    public static String wifiPayload(String ssid, String password) {
        return "WIFI:T:WPA;S:" + escape(ssid) + ";P:" + escape(password) + ";;";
    }

    private static String escape(String s) {
        StringBuilder b = new StringBuilder(s.length() + 4);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' || c == ';' || c == ',' || c == ':' || c == '"') {
                b.append('\\');
            }
            b.append(c);
        }
        return b.toString();
    }

    public int size() {
        return size;
    }

    public boolean dark(int x, int y) {
        return x >= 0 && y >= 0 && x < size && y < size && modules[y][x];
    }

    /** The code as an SVG path: what /__dev/qr serves, so a phone can scan it. */
    public String toSvg(int scale, int quiet) {
        int px = (size + quiet * 2) * scale;
        StringBuilder b = new StringBuilder(2048);
        b.append("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"").append(px)
                .append("\" height=\"").append(px).append("\" viewBox=\"0 0 ").append(px)
                .append(' ').append(px).append("\" shape-rendering=\"crispEdges\">");
        b.append("<rect width=\"100%\" height=\"100%\" fill=\"#ffffff\"/><path fill=\"#000000\" d=\"");
        for (int y = 0; y < size; y++) {
            int x = 0;
            while (x < size) {
                if (!dark(x, y)) {
                    x++;
                    continue;
                }
                int run = 1;
                while (x + run < size && dark(x + run, y)) {
                    run++;
                }
                int px0 = (x + quiet) * scale;
                int py0 = (y + quiet) * scale;
                b.append('M').append(px0).append(' ').append(py0)
                        .append('h').append(run * scale)
                        .append('v').append(scale)
                        .append('h').append(-run * scale).append('z');
                x += run;
            }
        }
        b.append("\"/></svg>");
        return b.toString();
    }

    /**
     * A module per {@code scale} pixels with a {@code quiet} module quiet zone,
     * as a PBM (P4) file — i.e. a picture anything can open, and the format the
     * host harness writes when you want to scan the code with your own phone.
     */
    public byte[] toPbm(int scale, int quiet) {
        int px = (size + quiet * 2) * scale;
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(px * px / 8 + 64);
        byte[] header = phototransfer.Response.utf8("P4\n" + px + " " + px + "\n");
        out.write(header, 0, header.length);
        int rowBytes = (px + 7) / 8;
        for (int y = 0; y < px; y++) {
            byte[] row = new byte[rowBytes];
            int my = y / scale - quiet;
            for (int x = 0; x < px; x++) {
                int mx = x / scale - quiet;
                if (dark(mx, my)) {
                    row[x >> 3] |= (byte) (0x80 >>> (x & 7));
                }
            }
            out.write(row, 0, row.length);
        }
        return out.toByteArray();
    }
}
