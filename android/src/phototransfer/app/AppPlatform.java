package phototransfer.app;

import android.content.Context;
import android.content.res.AssetManager;
import android.app.Activity;
import android.graphics.Bitmap;
import android.os.Build;
import android.os.Environment;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import phototransfer.CardIndex;
import phototransfer.Platform;

/** The camera's half of the Platform: a real card, real assets, a real LCD. */
public final class AppPlatform implements Platform {

    // DOS 8.3, because the card's FUSE layer rejects anything longer with
    // ENOENT -- silently, from the app's point of view. "PHOTOTRANSFER" is 13
    // characters and cost a debugging session: no log file at all.
    private static final String LOG_DIR = "PHOTOXFR";
    private static final String LOG_FILE = "LOG.TXT";
    /** the last mode, on the card: an install wipes app data, the card it does not */
    private static final String MODE_FILE = "MODE.TXT";
    private static final long FILES_TTL_MS = 30000;

    private final Context context;
    private final AssetManager assets;
    private final File card;

    private boolean logDirFailed;
    private static final int LOG_QUEUE = 400;
    /** how long lines are coalesced before hitting the card, and how many is too many to wait for */
    private static final long LOG_FLUSH_MS = 500;
    private static final int LOG_BATCH = 64;
    private final java.util.ArrayList<String> pending = new java.util.ArrayList<String>();
    private Thread writer;
    private List<CardIndex.Item> cache;
    private long cacheAt;

    AppPlatform(Context context) {
        this.context = context.getApplicationContext();
        this.assets = context.getAssets();
        this.card = Environment.getExternalStorageDirectory();
    }

    public File cardRoot() {
        return card;
    }

    public InputStream openAsset(String path) throws IOException {
        String name = path.startsWith("/") ? path.substring(1) : path;
        try {
            return assets.open(name);
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * Logging never blocks its caller. The card is reached through Sony's FUSE
     * layer, where a write can take tens of milliseconds or stall while the
     * camera's storage service is busy -- and this is called from the UI thread
     * on every keypress. So lines are queued and written by one daemon thread.
     * logcat still gets every line immediately, which is what a crash needs.
     */
    public void log(String line) {
        String text = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()) + "  " + line;
        android.util.Log.i("phototransfer", text);
        synchronized (pending) {
            if (pending.size() >= LOG_QUEUE) {
                pending.remove(0);
            }
            pending.add(text);
            if (writer == null) {
                writer = new Thread(new Runnable() {
                    public void run() {
                        writeLoop();
                    }
                }, "log");
                writer.setDaemon(true);
                writer.start();
            }
            pending.notifyAll();
        }
    }

    /**
     * Write everything queued right now, synchronously. Only for the moments when
     * the process is about to stop existing: the card copy is batched with a
     * 500 ms window, and a crash does not wait for it.
     */
    public void flushLog() {
        StringBuilder batch = new StringBuilder(2048);
        synchronized (pending) {
            for (int i = 0; i < pending.size(); i++) {
                batch.append(pending.get(i)).append('\n');
            }
            pending.clear();
        }
        append(batch.toString());
    }

    /**
     * A file that exists only while the app is running. Finding it at start-up
     * means the last session died instead of being left, which is the difference
     * between "the camera was switched off" and "it crashed and I do not know
     * when" when reading a log somebody sent you.
     */
    private static final String RUNNING = "RUNNING";

    /**
     * The camera's own clock, in milliseconds, taken from the card rather than
     * from the Android subsystem -- which starts at zero every boot and would put
     * every log line in 1970. The card's timestamps come from the camera, and do
     * not lie. Zero when there is no card to ask.
     */
    public long cardClock() {
        try {
            File dir = new File(card, LOG_DIR);
            long t = new File(dir, LOG_FILE).lastModified();
            return t > 0 ? t : dir.lastModified();
        } catch (Throwable e) {
            return 0;
        }
    }

    public boolean wasRunning() {
        try {
            return new File(new File(card, LOG_DIR), RUNNING).isFile();
        } catch (Throwable e) {
            return false;
        }
    }

    public void setRunning(boolean running) {
        try {
            File dir = new File(card, LOG_DIR);
            if (!dir.isDirectory() && !dir.mkdirs()) {
                return;
            }
            File marker = new File(dir, RUNNING);
            if (running) {
                new java.io.FileWriter(marker).close();
            } else {
                marker.delete();
            }
        } catch (Throwable e) {
            android.util.Log.w("phototransfer", "cannot update the RUNNING marker: " + e);
        }
    }

    /**
     * Lines are coalesced for up to {@code LOG_FLUSH_MS} and written in one go.
     * Every line used to mean its own open/append/close through Sony's FUSE layer,
     * which costs a file open, a cluster write, a FAT update and a directory
     * touch -- for sixty bytes. A phone scrolling the grid asks for twenty
     * thumbnails a second, so that was twenty of those per second on the card
     * that holds the photographs. Batched, it is two.
     */
    private void writeLoop() {
        StringBuilder batch = new StringBuilder(4096);
        while (true) {
            synchronized (pending) {
                while (pending.isEmpty()) {
                    try {
                        pending.wait();
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                long until = System.currentTimeMillis() + LOG_FLUSH_MS;
                while (pending.size() < LOG_BATCH) {
                    long left = until - System.currentTimeMillis();
                    if (left <= 0) {
                        break;
                    }
                    try {
                        pending.wait(left);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                for (int i = 0; i < pending.size(); i++) {
                    batch.append(pending.get(i)).append('\n');
                }
                pending.clear();
            }
            append(batch.toString());
            batch.setLength(0);
        }
    }

    private synchronized void append(String text) {
        File dir = new File(card, LOG_DIR);
        if (!dir.isDirectory() && !dir.mkdirs()) {
            // Not being able to write the log is worth one line in logcat: it is
            // how a wrong directory name (8.3!) or a read-only card shows itself.
            if (!logDirFailed) {
                logDirFailed = true;
                android.util.Log.w("phototransfer",
                        "cannot create " + dir + " — the card log is dead");
            }
            return;
        }
        FileOutputStream out = null;
        try {
            File f = new File(dir, LOG_FILE);
            // 128 KB is roughly 2 700 lines: a whole session, and still nothing
            // on a 4 GB card. A bug report is useless if the interesting part
            // rotated away a minute after it happened.
            if (f.length() > 128 * 1024) {
                File old = new File(dir, "LOG1.TXT");
                old.delete();
                f.renameTo(old);
            }
            out = new FileOutputStream(f, true);
            out.write(text.getBytes("UTF-8"));
        } catch (Exception e) {
            // a log that cannot be written never stops the app
        } finally {
            if (out != null) {
                try {
                    out.close();
                } catch (IOException e) {
                    // ignore
                }
            }
        }
    }

    /**
     * The last {@code maxLines} lines of PHOTOXFR/LOG.TXT. Read backwards from the
     * end rather than loading the file: it is capped at 64 KB, but the camera
     * is not the place to be generous with memory.
     */
    public String logTail(int maxLines) {
        File f = new File(new File(card, LOG_DIR), LOG_FILE);
        if (!f.isFile()) {
            return "(no log yet at " + f.getAbsolutePath() + ")";
        }
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(f, "r");
            long len = raf.length();
            int window = (int) Math.min(len, 48 * 1024);
            byte[] buf = new byte[window];
            raf.seek(len - window);
            raf.readFully(buf);
            String text = new String(buf, "UTF-8");
            String[] lines = text.split("\n");
            int from = Math.max(0, lines.length - maxLines);
            StringBuilder out = new StringBuilder(text.length());
            for (int i = from; i < lines.length; i++) {
                out.append(lines[i]).append('\n');
            }
            return out.toString();
        } catch (Exception e) {
            return "(cannot read the log: " + e + ")";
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

    private volatile Activity screenOwner;

    void setScreenOwner(Activity activity) {
        this.screenOwner = activity;
    }

    /**
     * Draws the running activity's view tree into a bitmap and encodes it as PNG.
     * The view may only be touched on the UI thread, so this marshals and waits —
     * /api/shot is a human-paced request, not a hot path.
     */
    public byte[] ownScreenPng() {
        final Activity activity = screenOwner;
        if (activity == null) {
            return null;
        }
        final byte[][] out = new byte[1][];
        final java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        activity.runOnUiThread(new Runnable() {
            public void run() {
                try {
                    android.view.View root = activity.getWindow().getDecorView();
                    int w = root.getWidth() > 0 ? root.getWidth() : 640;
                    int h = root.getHeight() > 0 ? root.getHeight() : 480;
                    Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                    android.graphics.Canvas c = new android.graphics.Canvas(b);
                    root.draw(c);
                    java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream(64 * 1024);
                    b.compress(Bitmap.CompressFormat.PNG, 100, bytes);
                    b.recycle();
                    out[0] = bytes.toByteArray();
                } catch (Throwable e) {
                    log("screenshot failed: " + e);
                } finally {
                    done.countDown();
                }
            }
        });
        try {
            done.await(4, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return out[0];
    }

    /**
     * "network" or "hotspot" as last chosen, or null when this card has never
     * seen the app. Deliberately a file rather than a preference: installing a
     * new APK over the app clears its private data, and being dropped back into
     * hotspot mode after every update is exactly the annoyance this avoids.
     */
    public String savedMode() {
        java.io.FileReader in = null;
        try {
            in = new java.io.FileReader(new File(new File(card, LOG_DIR), MODE_FILE));
            char[] buf = new char[24];
            int n = in.read(buf);
            return n <= 0 ? null : new String(buf, 0, n).trim();
        } catch (Throwable e) {
            return null;            // no card, no file, or a card that went away
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (IOException e) {
                    // nothing to do
                }
            }
        }
    }

    public void saveMode(String mode) {
        File dir = new File(card, LOG_DIR);
        if (!dir.isDirectory() && !dir.mkdirs()) {
            return;
        }
        java.io.FileWriter out = null;
        try {
            out = new java.io.FileWriter(new File(dir, MODE_FILE));
            out.write(mode);
            out.write("\n");
        } catch (Throwable e) {
            android.util.Log.w("phototransfer", "cannot save the mode: " + e);
        } finally {
            if (out != null) {
                try {
                    out.close();
                } catch (IOException e) {
                    // nothing to do
                }
            }
        }
    }

    public String model() {
        // Build.MODEL is "ScalarA" on every one of these bodies; the real name
        // lives in Sony's own properties: ScalarProperties.getString(PROP_MODEL_NAME)
        String m = scalarProperty("PROP_MODEL_NAME");
        if (empty(m)) {
            m = scalarProperty("PROP_MODEL_CODE");
        }
        if (empty(m)) {
            m = scalarString("getModelName");
        }
        if (empty(m)) {
            m = scalarString("getModel");
        }
        return empty(m) ? Build.MODEL : m;
    }

    public String firmware() {
        String f = scalarString("getFirmwareVersion");
        if (empty(f)) {
            f = scalarProperty("PROP_VERSION_SOFTWARE");
        }
        return empty(f) ? "?" : f;
    }

    private static boolean empty(String s) {
        return s == null || s.length() == 0 || "null".equals(s);
    }

    /**
     * ScalarProperties.getString(ScalarProperties.PROP_xxx) — the property key is
     * itself a constant in Sony's class, so it has to be read reflectively too.
     */
    private String scalarProperty(String keyField) {
        try {
            Class<?> cls = Class.forName("com.sony.scalar.sysutil.ScalarProperties");
            Object key = cls.getField(keyField).get(null);
            if (key == null) {
                return null;
            }
            Object value = cls.getMethod("getString", String.class).invoke(null, key);
            return value == null ? null : String.valueOf(value);
        } catch (Throwable e) {
            return null;
        }
    }

    /**
     * ScalarProperties is Sony's own class on the camera and absent everywhere
     * else, so it is only ever touched through reflection. Every call fails soft.
     */
    private String scalarString(String method) {
        try {
            Class<?> cls = Class.forName("com.sony.scalar.sysutil.ScalarProperties");
            Method m = cls.getMethod(method);
            Object v = m.invoke(null);
            return v == null ? null : String.valueOf(v);
        } catch (Throwable e) {
            return null;
        }
    }

    private volatile int walkFiles = -1;
    private volatile long walkMs;

    /** how many entries the last card walk found, and how long it took */
    public int lastWalkFiles() {
        return walkFiles;
    }

    public long lastWalkMs() {
        return walkMs;
    }

    public List<CardIndex.Item> listFiles(boolean refresh) throws IOException {
        long now = System.currentTimeMillis();
        synchronized (this) {
            if (!refresh && cache != null && now - cacheAt < FILES_TTL_MS) {
                return cache;
            }
            long t0 = now;
            cache = CardIndex.list(card);
            cacheAt = now;
            walkMs = System.currentTimeMillis() - t0;
            walkFiles = cache.size();
            log("card walk: " + walkFiles + " files in " + walkMs + "ms");
            return cache;
        }
    }

    public int maxConnections() {
        return 12;
    }

    public int assetCacheSeconds() {
        // Never cache the page's own assets. They are ~40 KB over a ~1 MB/s link,
        // and a camera is redeployed constantly: a 5-minute max-age hides every
        // change behind a cache that survives even a browser reload, which turns
        // "did my fix work?" into a question about the browser instead of the app.
        return 0;
    }

    public int throttleBps() {
        return 0;   // the camera's own Wi-Fi is the throttle
    }

    public int latencyMs() {
        return 0;
    }
}
