package phototransfer;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** URL space of the camera's little web app. Read-only, no authentication. */
public final class Router {

    /** Host-only dev endpoints (the simulator); null on the camera. */
    public interface Extra {
        Response route(HttpRequest req) throws Exception;
    }

    public static final String VERSION = "0.1.0";
    public static final int PROTOCOL = 1;

    private final Platform platform;

    /** how many lines a page may add to the log per session */
    private static final int CLIENT_LINES_MAX = 20;
    private int clientLines;
    private final Extra extra;
    private final Storage storage;
    private int serverPort = 8080;
    private final Map<String, byte[]> assetCache = new HashMap<String, byte[]>();

    /** how many items the last /api/files saw; -1 until that has happened */
    private int lastCount = -1;

    public Router(Platform platform, Extra extra) throws IOException {
        this.platform = platform;
        this.extra = extra;
        this.storage = new Storage(platform.cardRoot());
    }

    /** Told by the server once it knows which port it really got. */
    public void setPort(int port) {
        this.serverPort = port;
    }

    /** An IP literal, or localhost: anything else is somebody else's name. */
    static boolean isOurHost(String host) {
        if (host.startsWith("localhost") || host.startsWith("127.0.0.1")) {
            return true;
        }
        String h = host;
        int colon = h.lastIndexOf(':');
        if (colon > 0) {
            h = h.substring(0, colon);
        }
        if (h.length() == 0) {
            return false;
        }
        for (int i = 0; i < h.length(); i++) {
            char c = h.charAt(i);
            if (!((c >= '0' && c <= '9') || c == '.')) {
                return false;
            }
        }
        return h.indexOf('.') > 0;
    }

    public Response route(HttpRequest req) throws Exception {
        String path = req.path;

        // A request whose Host is a name (not an IP) did not come to us on
        // purpose: it is the phone's connectivity check, or a page the user
        // opened hoping for internet. Answer like a hotel network does --
        // redirect to the gallery -- which is what makes the system offer its
        // "sign in to network" sheet. Our own page is always reached by IP,
        // so this can never catch a real request of ours.
        String host = req.header("Host");
        if (host != null && host.length() > 0 && !isOurHost(host)) {
            String to = "http://" + req.localAddress + ":" + serverPort + "/";
            platform.log("captive redirect: " + host + " -> " + to);
            Response r = new Response(302, "text/plain; charset=utf-8");
            r.bytes = Response.utf8("open " + to + "\n");
            return r.header("Location", to).header("Cache-Control", "no-store");
        }



        // the simulator may intercept anything (that is how a Wi-Fi hiccup is
        // simulated); on the camera there is no extra handler at all
        if (extra != null) {
            Response r = extra.route(req);
            if (r != null) {
                return r;
            }
        }

        if (!"GET".equals(req.method) && !"HEAD".equals(req.method)) {
            return Response.error(405, "only GET and HEAD").header("Allow", "GET, HEAD");
        }

        if (path.equals("/") || path.equals("/index.html")) {
            return asset("/index.html");
        }
        if (path.equals("/favicon.ico")) {
            return new Response(204, "image/x-icon");
        }
        if (path.startsWith("/a/")) {
            return asset("/" + path.substring(3));
        }
        if (path.equals("/api/info")) {
            return Response.json(info());
        }
        if (path.equals("/api/files")) {
            return Response.json(fileList(req));
        }
        if (path.equals("/api/thumb")) {
            return preview(req, false);
        }
        if (path.equals("/api/preview")) {
            return preview(req, true);
        }
        if (path.equals("/api/exif")) {
            String p = req.query("p");
            File f;
            try {
                f = storage.resolve(p);
            } catch (HttpException e) {
                return Response.error(e.status, e.getMessage());
            }
            String kind = CardIndex.kindOf(f.getName());
            if (kind == null) {
                return Response.error(400, "not a photo");
            }
            return Response.json(Exif.toJson(f, kind)).header("Cache-Control", "max-age=3600");
        }
        if (path.equals("/api/shot")) {
            byte[] png = platform.ownScreenPng();
            if (png == null) {
                return Response.error(501, "this platform cannot draw its own screen");
            }
            return Response.ok("image/png", png).header("Cache-Control", "no-store");
        }
        if (path.startsWith("/api/client-log")) {
            // The page tells on itself: a JavaScript error in a browser on
            // somebody else's phone is otherwise invisible from the camera, and
            // "the grid is empty" is the most common report there is. Bounded on
            // purpose -- a few lines a session, short ones, so this cannot be
            // used to fill the card from a browser tab left open.
            String message = req.query("m");
            if (message == null || message.length() == 0) {
                return Response.error(400, "no message");
            }
            if (clientLines >= CLIENT_LINES_MAX) {
                return Response.error(429, "enough client reports for this session");
            }
            clientLines++;
            String clean = message.replace('\n', ' ').replace('\r', ' ');
            if (clean.length() > 300) {
                clean = clean.substring(0, 300) + "\u2026";
            }
            platform.log("client: " + clean);
            return Response.text("text/plain", "logged\n").header("Cache-Control", "no-store");
        }
        if (path.equals("/api/log")) {
            int lines = (int) req.queryLong("lines", 200);
            if (lines < 1 || lines > 2000) {
                lines = 200;
            }
            return Response.text("text/plain; charset=utf-8", platform.logTail(lines))
                    .header("Cache-Control", "no-cache");
        }
        if (path.equals("/api/file")) {
            return original(req);
        }
        return Response.error(404, "no such endpoint");
    }

    // --- endpoints ----------------------------------------------------------

    private String info() throws IOException {
        // never walk the card here: /api/files does that, and on the camera a
        // walk of 260 files is the difference between 300 ms and 9 s
        File root = platform.cardRoot();
        return "{\"app\":\"photo-transfer\",\"version\":" + Json.str(VERSION)
                + ",\"protocol\":" + PROTOCOL
                + ",\"model\":" + Json.str(platform.model())
                + ",\"firmware\":" + Json.str(platform.firmware())
                + ",\"count\":" + lastCount
                + ",\"card\":" + (root == null ? "null" : Json.str(root.getAbsolutePath()))
                + ",\"hotspot\":{\"ip\":\"192.168.122.1\",\"port\":8080}"
                + "}";
    }

    private String fileList(HttpRequest req) throws IOException {
        List<CardIndex.Item> items = files(req);
        long since = req == null ? 0 : req.queryLong("since", 0);
        String kind = req == null ? null : req.query("kind");
        int limit = req == null ? 0 : (int) req.queryLong("limit", 0);

        StringBuilder sb = new StringBuilder(256 + items.size() * 96);
        sb.append("{\"count\":").append(items.size()).append(",\"files\":[");
        int written = 0;
        for (int i = 0; i < items.size(); i++) {
            CardIndex.Item it = items.get(i);
            if (since > 0 && it.modified <= since) {
                continue;
            }
            if (kind != null && kind.length() > 0 && !kind.equals(it.kind)) {
                continue;
            }
            if (limit > 0 && written >= limit) {
                break;
            }
            if (written > 0) {
                sb.append(',');
            }
            sb.append("{\"p\":").append(Json.str(it.path))
                    .append(",\"s\":").append(it.size)
                    .append(",\"t\":").append(it.modified)
                    .append(",\"k\":").append(Json.str(it.kind))
                    .append('}');
            written++;
        }
        sb.append("]}");
        return sb.toString();
    }

    private Response preview(HttpRequest req, boolean large) throws IOException {
        String p = req.query("p");
        File f;
        String kind;
        try {
            f = storage.resolve(p);
            kind = CardIndex.kindOf(f.getName());
        } catch (HttpException e) {
            return Response.error(e.status, e.getMessage());
        }
        if (kind == null) {
            return Response.error(400, "not a photo: " + f.getName()
                    + " is neither jpg, arw, mp4 nor mts");
        }

        try {
            String size = req.query("size");
            if (size == null) {
                size = large ? "large" : "small";
            }
            Preview pv = Preview.of(f, kind, size);
            Response r;
            if (pv.file != null) {
                r = Response.file(pv.file, pv.contentType);
            } else {
                r = Response.ok(pv.contentType, pv.data);
            }
            return r.header("X-Orientation", String.valueOf(pv.orientation))
                    .header("Cache-Control", "max-age=3600");
        } catch (HttpException e) {
            return Response.error(e.status, e.getMessage());
        }
    }

    private Response original(HttpRequest req) throws IOException {
        String p = req.query("p");
        File f;
        try {
            f = storage.resolve(p);
        } catch (HttpException e) {
            return Response.error(e.status, e.getMessage());
        }
        long total = f.length();
        String type = contentTypeOf(f.getName());
        Response r;
        String range = req.header("Range");
        if (range != null) {
            ByteRange br = ByteRange.parse(range, total);
            if (br == null) {
                r = Response.file(f, type);
            } else if (br.unsatisfiable(total)) {
                return Response.error(416, "range not satisfiable")
                        .header("Content-Range", "bytes */" + total);
            } else {
                r = Response.range(f, type, br.start, br.length());
                r.header("Content-Range", br.contentRange(total));
            }
        } else {
            r = Response.file(f, type);
        }
        return r.header("Accept-Ranges", "bytes")
                .header("Content-Disposition", "attachment; filename=\"" + f.getName() + "\"");
    }

    // --- helpers ------------------------------------------------------------

    private List<CardIndex.Item> files(HttpRequest req) throws IOException {
        boolean refresh = req != null && "1".equals(req.query("refresh"));
        List<CardIndex.Item> items = platform.listFiles(refresh);
        lastCount = items.size();
        return items;
    }

    private Response asset(String name) throws IOException {
        if (!name.matches("/[A-Za-z0-9._-]+")) {
            return Response.error(404, "no such asset");
        }
        // the simulator asks for no caching at all, so that editing the web UI
        // is a reload and nothing else; the camera keeps assets in memory
        boolean keep = platform.assetCacheSeconds() > 0;
        byte[] cached = keep ? assetCache.get(name) : null;
        if (cached == null) {
            InputStream in = platform.openAsset(name);
            if (in == null) {
                return Response.error(404, "no such asset");
            }
            try {
                cached = readAll(in, 1024 * 1024);
            } finally {
                in.close();
            }
            if (keep) {
                assetCache.put(name, cached);
            }
        }
        Response r = Response.ok(contentTypeOf(name), cached);
        int secs = platform.assetCacheSeconds();
        return r.header("Cache-Control", secs <= 0 ? "no-cache" : "max-age=" + secs);
    }

    static String contentTypeOf(String name) {
        String n = name.toLowerCase();
        if (n.endsWith(".html")) {
            return "text/html; charset=utf-8";
        }
        if (n.endsWith(".js")) {
            return "application/javascript; charset=utf-8";
        }
        if (n.endsWith(".css")) {
            return "text/css; charset=utf-8";
        }
        if (n.endsWith(".svg")) {
            return "image/svg+xml";
        }
        if (n.endsWith(".png")) {
            return "image/png";
        }
        if (n.endsWith(".webmanifest") || n.endsWith(".json")) {
            return "application/json";
        }
        if (n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".thm")) {
            return "image/jpeg";
        }
        if (n.endsWith(".arw")) {
            return "image/x-sony-arw";
        }
        if (n.endsWith(".mp4")) {
            return "video/mp4";
        }
        if (n.endsWith(".mts")) {
            return "video/mp2t";
        }
        return "application/octet-stream";
    }

    static byte[] readAll(File f, int max) throws IOException {
        InputStream in = new java.io.FileInputStream(f);
        try {
            return readAll(in, max);
        } finally {
            in.close();
        }
    }

    static byte[] readAll(InputStream in, int max) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            if (out.size() > max) {
                throw new IOException("asset too large");
            }
        }
        return out.toByteArray();
    }
}
