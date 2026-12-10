package phototransfer;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;

/**
 * Everything the transfer web server needs from the machine it runs on.
 *
 * Two implementations exist:
 *   phototransfer.host.HostPlatform  - a plain JVM against a directory (the simulator)
 *   phototransfer.app.AppPlatform    - Android 2.3.7 on the camera
 *
 * Nothing in the server itself may touch android.* or java.nio.file, so the
 * exact same classes are compiled twice: once by the host harness, once into
 * the APK.
 */
public interface Platform {

    /** Root of the memory card (the camera's /android/mnt/sdcard). */
    File cardRoot();

    /**
     * A file from the app's web assets, by absolute path such as "/index.html".
     * Returns null when the asset does not exist.
     */
    InputStream openAsset(String path) throws IOException;

    /** One line per request, plus anything the app wants to say. */
    void log(String line);

    /**
     * The tail of the app's own log, newest last. Served by /api/log so that a
     * phone (or a laptop on the same network) can read what the camera thinks
     * without unplugging anything.
     */
    String logTail(int maxLines);

    /**
     * A PNG of the app's own screen, or null when the platform cannot draw one.
     * Served at /api/shot so the LCD can be looked at from a browser instead of
     * being described over the phone.
     */
    byte[] ownScreenPng();

    /** e.g. "ILCE-6000" */
    String model();

    /** e.g. "3.21" */
    String firmware();

    /**
     * The photos and clips to serve, newest first. The implementation owns the
     * cache: walking the card is expensive on the camera (~10 ms per file
     * through Sony's FUSE layer), so refresh is the only thing that forces it.
     */
    List<CardIndex.Item> listFiles(boolean refresh) throws IOException;

    int maxConnections();

    /** How long the browser may cache the page's own assets. 0 = do not cache. */
    int assetCacheSeconds();

    /** Response body rate cap in bytes/second. 0 = unlimited. */
    int throttleBps();

    /** Simulated one-way link latency in milliseconds. 0 = none. */
    int latencyMs();
}
