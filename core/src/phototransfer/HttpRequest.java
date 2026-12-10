package phototransfer;

/**
 * Parses the request head only (request line + headers). Bodies are ignored:
 * the only writes this server ever does are none at all.
 */
public final class HttpRequest {

    public final String method;
    public final String target;      // path including the query string
    public final String path;        // decoded path, always starts with "/"
    /** the local address this connection arrived on: our address on that network */
    public String localAddress = "127.0.0.1";
    private final java.util.Map<String, String> headers;
    private final java.util.Map<String, String> query;

    private HttpRequest(String method, String target, String path,
                        java.util.Map<String, String> headers,
                        java.util.Map<String, String> query) {
        this.method = method;
        this.target = target;
        this.path = path;
        this.headers = headers;
        this.query = query;
    }

    /**
     * Reads at most maxBytes of request head. Throws HttpException(400) on
     * anything that is not a well formed request line plus headers.
     */
    public static HttpRequest read(java.io.InputStream in, int maxBytes) throws HttpException, java.io.IOException {
        byte[] buf = new byte[maxBytes];
        int len = 0;
        int state = 0; // counts consecutive \r \n \r \n
        while (len < maxBytes) {
            int c = in.read();
            if (c < 0) {
                break;
            }
            buf[len++] = (byte) c;
            if (c == '\r') {
                if (state == 2) {
                    state = 3;
                } else {
                    state = 1;
                }
            } else if (c == '\n') {
                if (state == 1) {
                    state = 2;
                } else if (state == 3) {
                    break; // end of head
                } else {
                    state = 0;
                }
            } else {
                state = 0;
            }
        }
        if (len == 0) {
            throw new HttpException(400, "empty request");
        }
        String head = new String(buf, 0, len, "ISO-8859-1");
        String[] lines = head.split("\r?\n");
        String[] requestLine = lines[0].split(" ");
        if (requestLine.length < 2) {
            throw new HttpException(400, "bad request line");
        }
        String method = requestLine[0].toUpperCase();
        String target = requestLine[1];

        java.util.Map<String, String> headers = new java.util.LinkedHashMap<String, String>();
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon > 0) {
                headers.put(lines[i].substring(0, colon).trim().toLowerCase(),
                        lines[i].substring(colon + 1).trim());
            }
        }

        String path = target;
        String queryString = "";
        int q = target.indexOf('?');
        if (q >= 0) {
            path = target.substring(0, q);
            queryString = target.substring(q + 1);
        }
        path = decode(path);
        if (path.length() == 0 || path.charAt(0) != '/') {
            throw new HttpException(400, "path must start with /");
        }
        return new HttpRequest(method, target, path, headers, parseQuery(queryString));
    }

    private static java.util.Map<String, String> parseQuery(String s) {
        java.util.Map<String, String> map = new java.util.LinkedHashMap<String, String>();
        if (s.length() == 0) {
            return map;
        }
        String[] parts = s.split("&");
        for (int i = 0; i < parts.length; i++) {
            if (parts[i].length() == 0) {
                continue;
            }
            int eq = parts[i].indexOf('=');
            if (eq < 0) {
                map.put(decode(parts[i]), "");
            } else {
                map.put(decode(parts[i].substring(0, eq)), decode(parts[i].substring(eq + 1)));
            }
        }
        return map;
    }

    public String query(String name) {
        return query.get(name);
    }

    public long queryLong(String name, long fallback) {
        String v = query.get(name);
        if (v == null || v.length() == 0) {
            return fallback;
        }
        try {
            return Long.parseLong(v);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public String header(String name) {
        return headers.get(name.toLowerCase());
    }

    /** Percent-decoding, plus '+' as space (we only ever see query strings). */
    static String decode(String s) {
        if (s.indexOf('%') < 0 && s.indexOf('+') < 0) {
            return s;
        }
        byte[] out = new byte[s.length()];
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%' && i + 2 < s.length() + 0 && i + 2 <= s.length() - 1) {
                int hi = hex(s.charAt(i + 1));
                int lo = hex(s.charAt(i + 2));
                if (hi >= 0 && lo >= 0) {
                    out[n++] = (byte) ((hi << 4) | lo);
                    i += 2;
                    continue;
                }
                out[n++] = (byte) '%';
            } else if (c == '+') {
                out[n++] = ' ';
            } else {
                out[n++] = (byte) c;
            }
        }
        try {
            return new String(out, 0, n, "UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            throw new RuntimeException(e);
        }
    }

    private static int hex(char c) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        if (c >= 'a' && c <= 'f') {
            return c - 'a' + 10;
        }
        if (c >= 'A' && c <= 'F') {
            return c - 'A' + 10;
        }
        return -1;
    }
}
