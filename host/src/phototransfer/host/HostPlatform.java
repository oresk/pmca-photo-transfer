package phototransfer.host;

import phototransfer.CardIndex;
import phototransfer.Platform;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;

/** The simulator's stand-in for the camera: a folder that looks like a card. */
public final class HostPlatform implements Platform {

    private final File card;
    private final File web;
    private final String model;
    private final String firmware;

    /** mutable, so /__dev/scenario can change the world under the page */
    public volatile int kbps;
    public volatile int latencyMs;
    public volatile boolean emptyCard;
    public volatile boolean failing;

    private List<CardIndex.Item> cache;
    private long cacheAt;
    private final SimpleDateFormat clock = new SimpleDateFormat("HH:mm:ss.SSS");

    public HostPlatform(File card, File web, String model, String firmware, int kbps, int latencyMs) {
        this.card = card;
        this.web = web;
        this.model = model;
        this.firmware = firmware;
        this.kbps = kbps;
        this.latencyMs = latencyMs;
    }

    public File cardRoot() {
        return card;
    }

    public InputStream openAsset(String path) throws IOException {
        File f = new File(web, path.startsWith("/") ? path.substring(1) : path);
        if (!f.isFile()) {
            return null;
        }
        return new FileInputStream(f);
    }

    private static final int LOG_LINES = 400;
    private final java.util.ArrayDeque<String> logLines = new java.util.ArrayDeque<String>(LOG_LINES);

    public synchronized void log(String line) {
        String text = clock.format(new Date()) + "  " + line;
        System.out.println(text);
        if (logLines.size() >= LOG_LINES) {
            logLines.removeFirst();
        }
        logLines.addLast(text);
    }

    public synchronized String logTail(int maxLines) {
        StringBuilder b = new StringBuilder();
        int skip = Math.max(0, logLines.size() - maxLines);
        int i = 0;
        for (java.util.Iterator<String> it = logLines.iterator(); it.hasNext(); i++) {
            String line = it.next();
            if (i >= skip) {
                b.append(line).append('\n');
            }
        }
        return b.toString();
    }

    public byte[] ownScreenPng() {
        return null;   // the camera's screen is not this process's to draw
    }

    public String model() {
        return model;
    }

    public String firmware() {
        return firmware;
    }

    public List<CardIndex.Item> listFiles(boolean refresh) throws IOException {
        if (failing) {
            throw new IOException("simulated camera Wi-Fi failure");
        }
        synchronized (this) {
            if (emptyCard) {
                return java.util.Collections.emptyList();
            }
            long now = System.currentTimeMillis();
            if (refresh || cache == null || now - cacheAt > 5000) {
                cache = CardIndex.list(card);
                cacheAt = now;
            }
            return cache;
        }
    }

    public int maxConnections() {
        return 6;
    }

    /** editing the UI is the whole point here, so ask the browser not to cache it */
    public int assetCacheSeconds() {
        return 0;
    }

    public int throttleBps() {
        return kbps <= 0 ? 0 : kbps * 1000;
    }

    public int latencyMs() {
        return latencyMs;
    }
}
