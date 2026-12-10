package phototransfer.app;

import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;

/**
 * The thread that talks to the camera's Wi-Fi, and the one that talks to the LCD.
 *
 * Every WifiManager and Sony DirectManager call is a synchronous binder call
 * into a service that, on this body, can stop answering while the radio is being
 * switched. Made from the UI thread, one of those calls that never returns
 * freezes the panel -- and the only way out is the battery. That happened once
 * (docs/camera.md, "the freeze"): the process was alive, its server answered
 * HTTP, and no keypress or posted runnable ever ran again.
 *
 * So: one long-lived thread owns every such call, in submission order, and
 * results are handed back to whichever thread owns the views. One thread rather
 * than one per mode also means "stop the hotspot, then start station Wi-Fi"
 * cannot be reordered -- both go through the same queue.
 */
final class WifiAgent {

    private final HandlerThread thread;
    final Handler worker;
    private final Handler ui;

    WifiAgent() {
        thread = new HandlerThread("wifi");
        thread.start();
        worker = new Handler(thread.getLooper());
        ui = new Handler(Looper.getMainLooper());
    }

    /** Run this on the UI thread: anything that touches a View. */
    void ui(Runnable r) {
        ui.post(r);
    }

    void shutdown() {
        try {
            thread.quit();
        } catch (Throwable e) {
            // nothing to do: the process is going away anyway
        }
    }
}
