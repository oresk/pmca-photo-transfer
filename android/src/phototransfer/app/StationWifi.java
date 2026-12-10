package phototransfer.app;

import android.content.Context;
import android.net.DhcpInfo;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Handler;

import java.util.ArrayList;
import java.util.List;

/**
 * The other way to be reachable: instead of raising its own access point, the
 * camera joins a Wi-Fi that is already there — home, a hotel, a phone hotspot.
 * Then any computer on that network can open the page, and the phone does not
 * have to give up its internet connection to look at photos.
 *
 * Choosing is left to the network that is actually in the air:
 *
 *   exactly one known network visible  -> join it, no questions
 *   several visible                    -> ask, the list is on the LCD
 *   none visible                       -> say which ones are around instead
 *
 * The passwords are the camera's own business: `MENU → Wireless → Access Point
 * Set.` already stores them, so this only enables and reconnects.
 */
final class StationWifi {

    interface Listener {
        /** more than one known network is visible: the screen asks which */
        void onChoice(List<String> ssids);

        void onJoined(String ssid, String ip);

        void onFailed(String why, boolean retry);
    }

    private static final long POLL_MS = 700;
    private static final long SCAN_MS = 1800;
    /** how long to keep looking before believing that nothing is out there */
    private static final int MAX_SCANS = 40;
    private static final long TIMEOUT_MS = 25000;

    private final WifiManager wifi;
    private final WifiAgent agent;
    private final Handler handler;
    private final Listener listener;
    private final AppPlatform platform;

    private boolean running;
    private boolean polling;
    private long joinedAt;

    StationWifi(Context context, AppPlatform platform, Listener listener, WifiAgent agent) {
        this.wifi = (WifiManager) context.getSystemService(Context.WIFI_SERVICE);
        this.platform = platform;
        this.listener = listener;
        this.agent = agent;
        // every Wi-Fi call runs here, never on the thread that owns the views
        this.handler = agent.worker;
    }

    // The listener owns Views, so it is always called on the UI thread, whatever
    // thread produced the answer.
    private void tellFailed(final String why, final boolean retry) {
        agent.ui(new Runnable() {
            public void run() {
                listener.onFailed(why, retry);
            }
        });
    }

    private void tellChoice(List<String> ssids) {
        final List<String> copy = new ArrayList<String>(ssids);
        agent.ui(new Runnable() {
            public void run() {
                listener.onChoice(copy);
            }
        });
    }

    private void tellJoined(final String ssid, final String ip) {
        agent.ui(new Runnable() {
            public void run() {
                listener.onJoined(ssid, ip);
            }
        });
    }

    void start() {
        if (wifi == null) {
            tellFailed("This camera has no Wi-Fi", false);
            return;
        }
        running = true;
        handler.post(new Runnable() {
            public void run() {
                begin();
            }
        });
    }

    /** Runs on the Wi-Fi thread: the radio is not the UI's business. */
    private void begin() {
        try {
            if (!wifi.isWifiEnabled()) {
                wifi.setWifiEnabled(true);
            }
        } catch (Throwable e) {
            tellFailed("Cannot turn Wi-Fi on: " + e, false);
            return;
        }
        // let the radio settle, then look at what is actually in the air.
        // One scan is not enough on this body: the first getScanResults() after
        // the radio comes on can legitimately be empty, so try a few times
        // before giving up on the nicer "which one is in the air" logic.
        attempts = 0;
        handler.postDelayed(scan, SCAN_MS);
        requestScan();
    }

    private int attempts;

    /**
     * Is the radio actually up? {@code setWifiEnabled(true)} can return with it
     * still down on this body -- Sony's own Wi-Fi switch has the last word -- and
     * then both scans and {@code getConfiguredNetworks()} come back empty. That
     * looked exactly like "no networks saved", which is what the LCD said, and
     * sent the user hunting for a setting that was already correct.
     */
    private int state() {
        try {
            return wifi.getWifiState();
        } catch (Throwable e) {
            return WifiManager.WIFI_STATE_UNKNOWN;
        }
    }

    private boolean radioOn() {
        return state() == WifiManager.WIFI_STATE_ENABLED;
    }

    private void radioOff() {
        running = false;
        platform.log("scan: radio still off (state " + state() + ", attempts " + attempts + ")");
        tellFailed("Wi-Fi is off in the camera's own settings, so\n"
                + "there is nothing to scan. Switch it on in OpenMemories\n"
                + "Tweak or MENU \u2192 Wireless, then Fn again.", true);
    }

    private void requestScan() {
        try {
            wifi.startScan();
        } catch (Throwable e) {
            platform.log("startScan failed: " + e);
        }
    }

    private final Runnable scan = new Runnable() {
        public void run() {
            if (!running) {
                return;
            }
            attempts++;
            if (attempts > 1) {
                requestScan();
            }
            // a few seconds is enough for a radio that is going to come up
            if (!radioOn() && attempts >= 4) {
                radioOff();
                return;
            }
            if (attempts > MAX_SCANS) {
                platform.log("no scan results after " + MAX_SCANS + " tries: "
                        + "falling back to enabling every saved network");
                enableAll();
                return;
            }
            boolean decided = choose();
            if (!decided) {
                handler.postDelayed(this, SCAN_MS);
            }
        }
    };

    /**
     * Stops looking. It deliberately leaves the radio alone: switching to the
     * hotspot has to hand a working radio to Sony's DirectManager, and turning
     * Wi-Fi off here meant the next mode started with it down -- where this body
     * will not let an app bring it back up. The radio is switched off in one
     * place only, when the app is left (MainActivity.onPause).
     */
    void stop() {
        running = false;
        polling = false;
        handler.removeCallbacksAndMessages(null);
    }

    // --- choosing ------------------------------------------------------------

    @SuppressWarnings("rawtypes")
    private boolean choose() {
        if (!running) {
            return false;
        }
        List<String> known = configuredSsids();
        List<String> visible = visibleSsids();
        platform.log("known: " + spell(known));
        platform.log("in the air: " + spell(visible));

        List<String> both = new ArrayList<String>();
        List<String> withSignal = new ArrayList<String>();
        for (int i = 0; i < known.size(); i++) {
            String ssid = known.get(i);
            int level = levelOf(ssid);
            if (level != Integer.MIN_VALUE) {
                both.add(ssid);
                withSignal.add(ssid + "(" + level + ")");
            }
        }
        platform.log("known and visible: " + spell(withSignal));

        if (both.isEmpty()) {
            if (visible.isEmpty()) {
                return false; // nothing scanned yet: try again
            }
            tellFailed("The camera's saved Wi-Fi is not in the air ("
                    + few(visible) + ")", true);
            return true;
        }
        if (both.size() == 1) {
            join(both.get(0));
            return true;
        }
        tellChoice(both);
        return true;
    }

    /**
     * Two names are enough on a 3-inch panel: the eye only needs to recognise
     * whether its own network is one of them.
     */
    private static String few(List<String> names) {
        if (names.size() <= 2) {
            return spell(names);
        }
        return names.get(0) + ", " + names.get(1) + " \u2026";
    }

    /**
     * Last resort when scanning does not produce results at all: switch on every
     * saved network and let the supplicant pick, which is what worked before the
     * "ask the user" logic existed.
     */
    @SuppressWarnings("rawtypes")
    private void enableAll() {
        int enabled = 0;
        try {
            List networks = wifi.getConfiguredNetworks();
            for (int i = 0; networks != null && i < networks.size(); i++) {
                WifiConfiguration c = (WifiConfiguration) networks.get(i);
                if (c != null && c.networkId >= 0) {
                    wifi.enableNetwork(c.networkId, false);
                    enabled++;
                }
            }
        } catch (Throwable e) {
            platform.log("enableAll failed: " + e);
        }
        if (enabled == 0) {
            if (!radioOn()) {
                radioOff();
            } else {
                tellFailed("The camera has no Wi-Fi saved yet. Add yours in\n"
                        + "MENU \u2192 Wireless \u2192 Access Point Set.", false);
            }
            return;
        }
        try {
            wifi.reconnect();
        } catch (Throwable e) {
            platform.log("reconnect failed: " + e);
        }
        platform.log("enabled " + enabled + " saved network(s), waiting for an address");
        joinedAt = System.currentTimeMillis();
        polling = true;
        handler.postDelayed(poll, POLL_MS);
    }

    /** Join a network the listener chose (or the only one that was visible). */
    @SuppressWarnings("rawtypes")
    void join(String ssid) {
        if (!running) {
            return;
        }
        int netId = netIdOf(ssid);
        if (netId < 0) {
            tellFailed("The camera has forgotten " + ssid
                    + ". Re-add it in MENU \u2192 Wireless \u2192 Access Point Set.", false);
            return;
        }
        try {
            // now that we know this one is in range, it is safe to disable the others
            boolean ok = wifi.enableNetwork(netId, true);
            wifi.reconnect();
            platform.log("joining " + ssid + " (id " + netId + ") -> " + ok);
        } catch (Throwable e) {
            tellFailed("Cannot join " + ssid + ": " + e, true);
            return;
        }
        joinedAt = System.currentTimeMillis();
        polling = true;
        handler.postDelayed(poll, POLL_MS);
    }

    private final Runnable poll = new Runnable() {
        public void run() {
            if (!running || !polling) {
                return;
            }
            String ssid = null;
            String ip = null;
            try {
                WifiInfo info = wifi.getConnectionInfo();
                if (info != null) {
                    int address = info.getIpAddress();
                    ssid = info.getSSID();
                    if (address != 0) {
                        ip = format(address);
                    }
                    if (ip != null) {
                        // "it is slow" is usually a signal question, so record the
                        // answer while it is still true
                        platform.log("link: " + info.getRssi() + " dBm, "
                                + info.getLinkSpeed() + " Mbps");
                    }
                }
            } catch (Throwable e) {
                platform.log("wifi state: " + e);
            }
            if (ip != null) {
                polling = false;
                if (ssid == null || ssid.length() == 0 || "<unknown ssid>".equals(ssid)) {
                    ssid = "Wi-Fi";
                }
                tellJoined(ssid.replace("\"", ""), ip);
                return;
            }
            if (System.currentTimeMillis() - joinedAt > TIMEOUT_MS) {
                polling = false;
                tellFailed("Could not join " + ssid + ". Check the password in "
                        + "MENU \u2192 Wireless \u2192 Access Point Set.", false);
                return;
            }
            handler.postDelayed(this, POLL_MS);
        }
    };

    // --- the camera's own list of networks ----------------------------------

    @SuppressWarnings("rawtypes")
    private List<String> configuredSsids() {
        List<String> out = new ArrayList<String>();
        try {
            List networks = wifi.getConfiguredNetworks();
            if (networks == null) {
                return out;
            }
            for (int i = 0; i < networks.size(); i++) {
                WifiConfiguration c = (WifiConfiguration) networks.get(i);
                if (c != null && c.SSID != null) {
                    out.add(c.SSID.replace("\"", ""));
                }
            }
        } catch (Throwable e) {
            platform.log("cannot list saved networks: " + e);
        }
        return out;
    }

    @SuppressWarnings("rawtypes")
    private int netIdOf(String ssid) {
        try {
            List networks = wifi.getConfiguredNetworks();
            if (networks == null) {
                return -1;
            }
            for (int i = 0; i < networks.size(); i++) {
                WifiConfiguration c = (WifiConfiguration) networks.get(i);
                if (c != null && c.SSID != null && c.SSID.replace("\"", "").equals(ssid)) {
                    return c.networkId;
                }
            }
        } catch (Throwable e) {
            platform.log("netIdOf failed: " + e);
        }
        return -1;
    }

    @SuppressWarnings("rawtypes")
    private List<String> visibleSsids() {
        List<String> out = new ArrayList<String>();
        try {
            List results = wifi.getScanResults();
            if (results == null) {
                return out;
            }
            for (int i = 0; i < results.size(); i++) {
                ScanResult r = (ScanResult) results.get(i);
                if (r != null && r.SSID != null && r.SSID.length() > 0 && !out.contains(r.SSID)) {
                    out.add(r.SSID);
                }
            }
        } catch (Throwable e) {
            platform.log("scan results failed: " + e);
        }
        return out;
    }

    @SuppressWarnings("rawtypes")
    private int levelOf(String ssid) {
        try {
            List results = wifi.getScanResults();
            if (results == null) {
                return Integer.MIN_VALUE;
            }
            for (int i = 0; i < results.size(); i++) {
                ScanResult r = (ScanResult) results.get(i);
                if (r != null && ssid.equals(r.SSID)) {
                    return r.level;
                }
            }
        } catch (Throwable e) {
            // fall through
        }
        return Integer.MIN_VALUE;
    }

    private static String spell(List<String> list) {
        if (list.isEmpty()) {
            return "(none)";
        }
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) {
                b.append(", ");
            }
            b.append(list.get(i));
        }
        return b.toString();
    }

    /** Android hands out the IPv4 address as a little-endian int. */
    static String format(int address) {
        return (address & 0xff) + "." + ((address >> 8) & 0xff) + "."
                + ((address >> 16) & 0xff) + "." + ((address >> 24) & 0xff);
    }

    /** The gateway is the router; useful in the log when a page will not load. */
    String gateway() {
        try {
            DhcpInfo dhcp = wifi.getDhcpInfo();
            return dhcp == null ? "?" : format(dhcp.gateway);
        } catch (Throwable e) {
            return "?";
        }
    }
}
