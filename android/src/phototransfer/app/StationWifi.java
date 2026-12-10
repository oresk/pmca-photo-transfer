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
    private final Handler handler = new Handler();
    private final Listener listener;
    private final AppPlatform platform;

    private boolean running;
    private boolean polling;
    private long joinedAt;

    StationWifi(Context context, AppPlatform platform, Listener listener) {
        this.wifi = (WifiManager) context.getSystemService(Context.WIFI_SERVICE);
        this.platform = platform;
        this.listener = listener;
    }

    void start() {
        if (wifi == null) {
            listener.onFailed("This camera has no Wi-Fi", false);
            return;
        }
        running = true;
        try {
            if (!wifi.isWifiEnabled()) {
                wifi.setWifiEnabled(true);
            }
        } catch (Throwable e) {
            listener.onFailed("Cannot turn Wi-Fi on: " + e, false);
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

    void stop() {
        running = false;
        polling = false;
        handler.removeCallbacksAndMessages(null);
        try {
            if (wifi != null) {
                wifi.setWifiEnabled(false);
            }
        } catch (Throwable e) {
            platform.log("turning Wi-Fi off failed: " + e);
        }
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
            listener.onFailed("The camera's saved Wi-Fi is not in the air ("
                    + few(visible) + ")", true);
            return true;
        }
        if (both.size() == 1) {
            join(both.get(0));
            return true;
        }
        listener.onChoice(both);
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
            listener.onFailed("The camera has no Wi-Fi saved yet. Add yours in\n"
                    + "MENU \u2192 Wireless \u2192 Access Point Set.", false);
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
            listener.onFailed("The camera has forgotten " + ssid
                    + ". Re-add it in MENU \u2192 Wireless \u2192 Access Point Set.", false);
            return;
        }
        try {
            // now that we know this one is in range, it is safe to disable the others
            boolean ok = wifi.enableNetwork(netId, true);
            wifi.reconnect();
            platform.log("joining " + ssid + " (id " + netId + ") -> " + ok);
        } catch (Throwable e) {
            listener.onFailed("Cannot join " + ssid + ": " + e, true);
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
                }
            } catch (Throwable e) {
                platform.log("wifi state: " + e);
            }
            if (ip != null) {
                polling = false;
                if (ssid == null || ssid.length() == 0 || "<unknown ssid>".equals(ssid)) {
                    ssid = "Wi-Fi";
                }
                listener.onJoined(ssid.replace("\"", ""), ip);
                return;
            }
            if (System.currentTimeMillis() - joinedAt > TIMEOUT_MS) {
                polling = false;
                listener.onFailed("Could not join " + ssid + ". Check the password in "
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
