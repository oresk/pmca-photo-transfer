package phototransfer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A deliberately small HTTP/1.1 server: one response per connection
 * ("Connection: close"), a hard cap on concurrent connections, 32 KB chunks,
 * and an optional byte-rate cap so the simulated link can be as slow as the
 * camera's real Wi-Fi.
 */
public final class Server implements Runnable {

    private final Platform platform;
    private final Router router;
    private final int port;
    private final Semaphore slots;
    private final int slotsMax;

    private volatile ServerSocket socket;
    private volatile boolean running;
    private Thread acceptThread;

    private final AtomicLong requests = new AtomicLong();
    private final AtomicLong bytesSent = new AtomicLong();
    // what the phone asked for most recently: the one line that says whether the
    // page is idle, scrolling thumbnails, or pulling a 25 MB original
    private final AtomicLong failures = new AtomicLong();
    private volatile int peakConnections;
    private final AtomicBoolean greeted = new AtomicBoolean();
    private volatile String lastRequest = "-";
    private volatile int lastStatus;
    private volatile long lastMs;
    private final long startedAt = System.currentTimeMillis();

    public Server(Platform platform, Router router, int port) {
        this.platform = platform;
        this.router = router;
        this.port = port;
        int max = platform.maxConnections();
        this.slotsMax = max <= 0 ? 6 : max;
        this.slots = new Semaphore(slotsMax);
    }

    public int port() {
        return socket == null ? port : socket.getLocalPort();
    }

    public long requests() {
        return requests.get();
    }

    public long bytesSent() {
        return bytesSent.get();
    }

    /** e.g. "GET /api/thumb"; "-" before anything was served */
    public String lastRequest() {
        return lastRequest;
    }

    public int lastStatus() {
        return lastStatus;
    }

    public long lastMilliseconds() {
        return lastMs;
    }

    /** responses with a 4xx or 5xx status: the count worth reading in a bug report */
    public long failures() {
        return failures.get();
    }

    /** the most request slots ever busy at once */
    public int peakConnections() {
        return peakConnections;
    }

    /** how many request slots are in use right now (0..maxConnections) */
    public int activeConnections() {
        try {
            return slotsMax - slots.availablePermits();
        } catch (Throwable e) {
            return 0;
        }
    }

    public long uptime() {
        return System.currentTimeMillis() - startedAt;
    }

    public void start() throws IOException {
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress(port));
        this.socket = ss;
        this.running = true;
        // the accept loop keeps the JVM alive; connections are daemons
        acceptThread = new Thread(this, "phototransfer-accept");
        acceptThread.start();
        platform.log("listening on port " + ss.getLocalPort()
                + " (card " + platform.cardRoot() + ", "
                + platform.throttleBps() / 1000 + " kB/s, "
                + platform.latencyMs() + " ms latency)");
    }

    public void stop() {
        running = false;
        try {
            if (socket != null) {
                socket.close();
            }
        } catch (IOException e) {
            // ignore
        }
    }

    public void run() {
        while (running) {
            Socket s = null;
            try {
                s = socket.accept();
            } catch (IOException e) {
                if (!running) {
                    return;
                }
                platform.log("accept failed: " + e);
                continue;
            }
            try {
                slots.acquire();
                int busy = slotsMax - slots.availablePermits();
                if (busy > peakConnections) {
                    peakConnections = busy;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                close(s);
                return;
            }
            Thread t = new Thread(new Connection(s), "phototransfer-conn");
            t.setDaemon(true);
            t.start();
        }
    }

    private void close(Socket s) {
        try {
            if (s != null) {
                s.close();
            }
        } catch (IOException e) {
            // ignore
        }
    }

    /** a request target, short enough to sit on a log line */
    private static String shorten(String s) {
        return s.length() <= 120 ? s : s.substring(0, 120) + "\u2026";
    }

    /** the first frames of a throwable, for a log somebody else will read */
    static String trace(Throwable e) {
        StringBuilder out = new StringBuilder();
        StackTraceElement[] frames = e.getStackTrace();
        int n = frames.length < 8 ? frames.length : 8;
        for (int i = 0; i < n; i++) {
            out.append("    at ").append(frames[i]).append('\n');
        }
        Throwable cause = e.getCause();
        if (cause != null && cause != e) {
            out.append("  caused by ").append(cause).append('\n');
        }
        return out.toString().trim();
    }

    private final class Connection implements Runnable {

        private final Socket socket;

        Connection(Socket socket) {
            this.socket = socket;
        }

        public void run() {
            long t0 = System.currentTimeMillis();
            String what = "-";
            int status = 500;
            long sent = 0;
            Response res = null;
            String where = null;
            try {
                socket.setSoTimeout(15000);
                socket.setTcpNoDelay(true);
                InputStream in = socket.getInputStream();
                OutputStream rawOut = socket.getOutputStream();
                HttpRequest req;
                try {
                    req = HttpRequest.read(in, 16384);
                } catch (HttpException e) {
                    if ("empty request".equals(e.getMessage())) {
                        // a browser preconnect: the socket is opened and dropped
                        // without a byte. Not an error, and not worth a 500.
                        what = "-";
                        status = 0;
                        return;
                    }
                    writeHead(rawOut, Response.error(e.status, e.getMessage()), false, null);
                    return;
                }
                req.localAddress = socket.getLocalAddress().getHostAddress();
                what = req.method + " " + req.path;
                // kept apart from `what` on purpose: successful requests are
                // logged without their query string, so a browsing session does
                // not write somebody's filenames to the card 20 times a second.
                // A failure is the one case where the file is the point.
                where = req.target;
                // (res is filled by the router below; the finally block logs why)
                if (greeted.compareAndSet(false, true)) {
                    // once per session: which browser and which device is asking,
                    // because "share does nothing" means something different on
                    // an iPhone than on Android
                    String ua = req.header("User-Agent");
                    platform.log("first client: " + socket.getInetAddress().getHostAddress()
                            + " \u2014 " + (ua == null ? "no user-agent" : ua));
                }
                try {
                    res = router.route(req);
                } catch (HttpException e) {
                    res = Response.error(e.status, e.getMessage());
                } catch (Throwable e) {
                    // Throwable, not Exception: an OutOfMemoryError in a request
                    // would otherwise kill the connection thread with no trace in
                    // any log, which is the hardest kind of report to act on.
                    platform.log("router failed: " + e);
                    platform.log(trace(e));
                    res = Response.error(500, "internal error");
                }
                status = res.status;
                if (platform.latencyMs() > 0) {
                    sleep(platform.latencyMs());
                }
                boolean headOnly = "HEAD".equals(req.method);
                writeHead(rawOut, res, headOnly, req);
                if (!headOnly && res.status != 204) {
                    sent = writeBody(rawOut, res);
                }
                rawOut.flush();
            } catch (IOException e) {
                // client went away (very common: the browser aborts thumbnails
                // when you scroll past them). Worth a line, not a stack.
                platform.log(what + " aborted: " + e.getMessage());
            } finally {
                requests.incrementAndGet();
                bytesSent.addAndGet(sent);
                long ms = System.currentTimeMillis() - t0;
                if (status != 0) {
                    lastRequest = what;
                    lastStatus = status;
                    lastMs = ms;
                }
                if (status >= 400) {
                    failures.incrementAndGet();
                }
                if (status == 0) {
                    platform.log("preconnect: client left without a request (" + ms + "ms)");
                } else {
                    platform.log(what + " " + status + " " + sent + "B " + ms + "ms"
                            + (ms > 1500 ? "  SLOW" : "")
                            + (status >= 400 && where != null ? "  for " + shorten(where) : ""));
                    if (status >= 400 && res != null && res.note != null) {
                        platform.log("  because: " + res.note);
                    }
                }
                close(socket);
                slots.release();
            }
        }

        private long writeBody(OutputStream out, Response res) throws IOException {
            InputStream body = res.body();
            byte[] buf = new byte[32 * 1024];
            long remaining = res.length();
            long sent = 0;
            int bps = platform.throttleBps();
            long start = System.currentTimeMillis();
            try {
                while (remaining > 0) {
                    int want = (int) Math.min(buf.length, remaining);
                    int n = body.read(buf, 0, want);
                    if (n <= 0) {
                        break;
                    }
                    out.write(buf, 0, n);
                    sent += n;
                    remaining -= n;
                    if (bps > 0) {
                        pace(out, sent, start, bps);
                    }
                }
            } finally {
                body.close();
            }
            return sent;
        }

        /** Sleep just enough that the average rate stays at or under bps. */
        private void pace(OutputStream out, long sent, long start, int bps) throws IOException {
            out.flush();
            long expectedMs = sent * 1000L / bps;
            long actualMs = System.currentTimeMillis() - start;
            long wait = expectedMs - actualMs;
            if (wait > 0) {
                sleep(wait);
            }
        }

        private void writeHead(OutputStream out, Response res, boolean headOnly, HttpRequest req)
                throws IOException {
            StringBuilder h = new StringBuilder(256);
            h.append("HTTP/1.1 ").append(res.status).append(' ')
                    .append(Response.reason(res.status)).append("\r\n");
            h.append("Content-Type: ").append(res.contentType).append("\r\n");
            h.append("Content-Length: ").append(res.length()).append("\r\n");
            h.append("Connection: close\r\n");
            h.append("Server: phototransfer/").append(Router.VERSION).append("\r\n");
            for (java.util.Map.Entry<String, String> e : res.headers.entrySet()) {
                h.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
            }
            h.append("\r\n");
            out.write(h.toString().getBytes("ISO-8859-1"));
            out.flush();
        }

        private void sleep(long ms) {
            try {
                Thread.sleep(ms);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
