package phototransfer.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.Handler;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.TextView;

import phototransfer.PhotoTransfer;
import phototransfer.Qr;
import phototransfer.Server;

/**
 * The camera's screen: one page, no dialogs.
 *
 * It makes the camera reachable one of two ways and serves the card:
 *   hotpot   the camera's own Wi-Fi Direct access point (nothing to set up)
 *   network  the camera joins a Wi-Fi that is already there (home, hotel, a
 *            phone hotspot), using the networks its own menu already knows
 *
 * Two QR codes do the phone side: the first joins the Wi-Fi, the second opens
 * the page. Nothing gets typed on a 3-inch screen.
 *
 * Everything that talks to Sony is broadcast and reflection; everything that
 * serves files is the shared code in core/, which is also what the host harness
 * runs.
 */
public class MainActivity extends Activity
        implements DirectHotspot.Listener, StationWifi.Listener {

    private static final String APO_ACTION = "com.android.server.DAConnectionManagerService.apo";
    private static final String APP_INFO_ACTION =
            "com.android.server.DAConnectionManagerService.AppInfoReceive";
    // Port 80 would make the address just the IP. An ordinary Android app cannot
    // bind a privileged port, so this is tried first and fallen back from — the
    // log says which one we actually got.
    private static final int[] PORTS = {80, 8080};
    private int port = 8080;
    private static final String HOTSPOT_IP = "192.168.122.1";   // the camera, as group owner

    private TextView status;
    private TextView modeLine;
    private TextView netLabel;
    private TextView ssid;
    private TextView passLabel;
    private TextView password;
    private TextView footer;
    private android.view.View dbg;
    private TextView dbgRequests;
    private TextView dbgActive;
    private TextView dbgLast;
    private TextView dbgCard;
    private TextView dbgHeap;
    private TextView dbgTitle;
    private TextView dbgUptime;
    private boolean debugOn;
    /** what PHOTOXFR/MODE.TXT said when the app started, so it is only rewritten when it changes */
    private String cardMode;
    private ImageView qr;
    private TextView qrLabel;
    private TextView qrUrl;
    private android.view.View confirmView;
    private TextView confirmTitle;
    private TextView confirmHint;
    /** true while the mode is one that a keypress can switch */
    private boolean canRetrySearch;
    /** what the confirm panel is asking about: 0 nothing, 1 mode, 2 leaving */
    private int asking;
    private android.widget.LinearLayout picker;
    private android.widget.LinearLayout pickerItems;
    private TextView pickerTitle;
    private java.util.List<String> choices;
    private int choiceIndex;

    private AppPlatform platform;
    /** every Wi-Fi call goes through this, never through the UI thread */
    private WifiAgent wifiAgent;
    private Server server;
    private DirectHotspot hotspot;
    private StationWifi station;
    private final Handler ticker = new Handler();

    private boolean serverStarted;
    private String serverError;
    private boolean stationMode;
    private phototransfer.CaptiveDns captiveDns;
    /** in network mode the address is unknown until DHCP hands one out */
    private boolean addressKnown;
    private int batteryPercent = -1;
    private android.content.SharedPreferences prefs;
    /** the code currently on screen, so switching between the two costs nothing */
    private String shownPayload;
    private Bitmap shownBitmap;
    private String pageUrl = "http://" + HOTSPOT_IP + ":" + 8080 + "/";
    /** which of the two codes is on screen: 0 = join the Wi-Fi, 1 = open the page */
    private int qrIndex;
    private String wifiPayload;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.main);

        status = (TextView) findViewById(R.id.status);
        modeLine = (TextView) findViewById(R.id.mode);
        netLabel = (TextView) findViewById(R.id.netlabel);
        ssid = (TextView) findViewById(R.id.ssid);
        passLabel = (TextView) findViewById(R.id.passlabel);
        password = (TextView) findViewById(R.id.password);
        qrUrl = (TextView) findViewById(R.id.qr_url);
        footer = (TextView) findViewById(R.id.footer);
        dbg = findViewById(R.id.dbg);
        dbgRequests = (TextView) findViewById(R.id.dbg_requests);
        dbgActive = (TextView) findViewById(R.id.dbg_active);
        dbgLast = (TextView) findViewById(R.id.dbg_last);
        dbgCard = (TextView) findViewById(R.id.dbg_card);
        dbgHeap = (TextView) findViewById(R.id.dbg_heap);
        dbgTitle = (TextView) findViewById(R.id.dbg_title);
        dbgUptime = (TextView) findViewById(R.id.dbg_uptime);
        qr = (ImageView) findViewById(R.id.qr);
        qrLabel = (TextView) findViewById(R.id.qr_label);
        confirmView = findViewById(R.id.confirm);
        confirmTitle = (TextView) findViewById(R.id.confirm_title);
        confirmHint = (TextView) findViewById(R.id.confirm_hint);
        picker = (android.widget.LinearLayout) findViewById(R.id.picker);
        pickerItems = (android.widget.LinearLayout) findViewById(R.id.picker_items);
        pickerTitle = (TextView) findViewById(R.id.picker_title);

        platform = new AppPlatform(this);
        platform.setScreenOwner(this);
        installCrashHandler();
        logSessionStart();
        wifiAgent = new WifiAgent();
        // app-private, not on the card: the last mode, and the hotspot's name and
        // key so both codes can be drawn before the radio has even started
        prefs = getSharedPreferences("phototransfer", MODE_PRIVATE);
        // the card outlives an install, the app's private data does not
        cardMode = platform.savedMode();
        stationMode = cardMode != null ? "network".equals(cardMode)
                                       : prefs.getBoolean("station", false);
    }

    /** "http://10.0.0.5/" when we got port 80, "http://10.0.0.5:8080/" otherwise */
    private String urlFor(String host) {
        return "http://" + host + (port == 80 ? "" : ":" + port) + "/";
    }

    /**
     * The one thing a log is worth having for: a crash that happened on a camera
     * nobody can reach. The card copy is batched, so without this the last
     * seconds before the death -- the interesting ones -- would never be written.
     */
    /** seconds since the camera booted, as an integer: the clock every line is on */
    private static long tick() {
        return android.os.SystemClock.elapsedRealtime() / 1000;
    }

    private void installCrashHandler() {
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            public void uncaughtException(Thread t, Throwable e) {
                try {
                    platform.log("CRASH: uncaught " + e + " in thread \"" + t.getName() + "\"");
                    platform.log(android.util.Log.getStackTraceString(e).trim());
                    platform.log("CRASH: heap " + heap()
                            + ", camera up " + (android.os.SystemClock.elapsedRealtime() / 1000)
                            + "s, last request " + (server == null ? "-" : server.lastRequest()));
                    // with a deadline: a crash handler that hangs is worse than a
                    // crash, because the panel stays on the crashing app forever
                    Thread flusher = new Thread(new Runnable() {
                        public void run() {
                            platform.flushLog();
                        }
                    }, "crash-flush");
                    flusher.setDaemon(true);
                    flusher.start();
                    flusher.join(2000);
                } catch (Throwable ignored) {
                    // a crash handler that throws is worse than none
                }
                if (previous != null) {
                    previous.uncaughtException(t, e);
                }
            }
        });
    }

    /**
     * Everything a stranger's log needs to be actionable without the camera: which
     * build, on what body, how long the camera had been up, how much room the app
     * has to work in -- and whether the previous session ended or died.
     */
    private void logSessionStart() {
        String version = "?";
        String code = "?";
        try {
            android.content.pm.PackageInfo info = getPackageManager()
                    .getPackageInfo(getPackageName(), 0);
            version = info.versionName;
            code = String.valueOf(info.versionCode);
        } catch (Throwable e) {
            // an unreadable manifest is not worth failing a start over
        }
        boolean crashed = platform.wasRunning();
        platform.setRunning(true);

        long freeMb = -1;
        try {
            freeMb = platform.cardRoot().getUsableSpace() / (1024 * 1024);
        } catch (Throwable e) {
            // no card, no number
        }
        platform.log("photo-transfer " + version + " (" + code + ") on "
                + platform.model() + " fw " + platform.firmware()
                + ", camera up " + (android.os.SystemClock.elapsedRealtime() / 1000) + "s"
                + ", heap max " + (Runtime.getRuntime().maxMemory() / (1024 * 1024)) + " MB"
                + (freeMb < 0 ? "" : ", card free " + freeMb + " MB"));
        // The Android subsystem's clock starts at zero when the camera boots, so
        // a wall-clock date here would be 1970 and a lie. Line times are therefore
        // time since boot, which is what every other line already shows.
        long cardClock = platform.cardClock();
        platform.log("session start at uptime " + tick() + "s"
                + (cardClock > 0
                   ? ", camera clock " + new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm",
                        java.util.Locale.US).format(new java.util.Date(cardClock))
                   : "")
                + (crashed ? " \u2014 the previous session did not exit cleanly" : ""));
    }

    @Override
    protected void onDestroy() {
        if (wifiAgent != null) {
            wifiAgent.shutdown();
            wifiAgent = null;
        }
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        platform.log("resume: model " + platform.model() + " fw " + platform.firmware()
                + " card " + platform.cardRoot() + " ("
                + (platform.cardRoot() == null ? "null"
                   : platform.cardRoot().isDirectory() ? "present" : "missing") + ")");
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        notifyAppInfo();
        setAutoPowerOff(false);

        probeNfc();
        startServer();
        applyMode();
        rememberMode();      // a first run after an install writes the card's copy
        ticker.post(tick);
    }

    @Override
    protected void onPause() {
        super.onPause();
        ticker.removeCallbacks(tick);
        // Stop what we started, and nothing else. The camera's Wi-Fi is not ours:
        // OpenMemories Tweak's "Enable Wifi" is described as a permanent
        // connection, so an app that switched the radio off on the way out would
        // silently undo the user's own setting -- and, since an app cannot switch
        // it back on, leave the camera off the network until they went back into
        // Tweak. There used to be a card file that opted out of switching the
        // radio off; it was written when that seemed like a courtesy, and it is
        // gone now that the courtesy is unconditional.
        platform.log("pause: stopping the server (leaving Wi-Fi as the camera has it)");
        logSessionEnd();
        stopRadio();
        stopServer();
        setAutoPowerOff(true);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    /**
     * Key handling is deliberately generous, because the scan codes differ
     * between bodies and we cannot look them up from here:
     *   MENU / trash / back   leave (restores Wi-Fi and auto-power-off, unless
     *                         adb is enabled)
     *   Fn                    ask to switch hotspot <-> network (centre = yes,
     *                         Fn again = no)
     *   centre                answer that question, retry a network search that
     *                         found nothing, or pick from the network list
     *   anything else         show the other QR code
     * Everything pressed is written to the footer and the log, so the mapping
     * for any body can be read off the screen instead of guessed.
     */
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        int scan = event.getScanCode();
        // every press, with both numbers: this is how the key table in
        // docs/camera.md was built and how the next body will be mapped
        platform.log("key: key " + keyCode + " scan " + scan);

        if (picker.getVisibility() == android.view.View.VISIBLE && handlePickerKey(keyCode, scan)) {
            return true;
        }

        if (confirmView.getVisibility() == android.view.View.VISIBLE) {
            // centre says yes, Fn says no, MENU asks again later
            if (KeyMap.isCentre(keyCode, scan)) {
                int what = asking;
                hideConfirm();
                if (what == 2) {
                    finish();
                } else {
                    switchMode();
                }
            } else if (KeyMap.isNo(keyCode, scan)) {
                hideConfirm();
            }
            return true;
        }
        if (KeyMap.AEL > 0 && scan == KeyMap.AEL) {
            toggleDebug();
            return true;
        }
        if (KeyMap.isLeave(keyCode, scan)) {
            askToLeave();
            return true;
        }
        if (KeyMap.isFn(scan)) {
            askToSwitch();
            return true;
        }
        // nothing to join, and the scan gave up: centre tries the search again
        if (stationMode && canRetrySearch && KeyMap.isCentre(keyCode, scan)) {
            canRetrySearch = false;
            status.setText("looking again\u2026");
            applyMode();
            return true;
        }
        if (scan == KeyMap.PLAY) {
            return true; // the playback button does nothing while serving
        }
        // everything else — wheel, four-way, Fn — steps to the other code
        if (!KeyMap.isWheel(scan)) {
            qrIndex = codeCount() > 1 ? (qrIndex + 1) % codeCount() : 0;
            renderCode();
        }
        return true;
    }

    /**
     * The picker, when more than one known network is in the air: up/down to
     * move, centre to join, MENU to give up and go back to the hotspot.
     */
    private boolean handlePickerKey(int keyCode, int scan) {
        boolean up = KeyMap.isUp(keyCode, scan);
        boolean down = KeyMap.isDown(keyCode, scan);
        if (up || down) {
            int n = choices.size();
            choiceIndex = ((choiceIndex + (down ? 1 : -1)) % n + n) % n;
            renderPicker();
            return true;
        }
        if (KeyMap.isCentre(keyCode, scan) || KeyMap.isFn(scan)) {
            String ssid = choices.get(choiceIndex);
            hidePicker();
            status.setText("joining " + ssid + "\u2026");
            qrLabel.setText("");
            if (station != null) {
                station.join(ssid);
            }
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_MENU || scan == KeyMap.MENU) {
            hidePicker();
            stationMode = false;
            rememberMode();
            applyMode();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_BACK || scan == KeyMap.TRASH) {
            finish();
            return true;
        }
        return true;
    }

    private void showPicker(java.util.List<String> ssids) {
        choices = ssids;
        choiceIndex = 0;
        platform.log("asking which network: " + ssids);
        renderPicker();
        picker.setVisibility(android.view.View.VISIBLE);
        status.setText("which network?");
    }

    private void hidePicker() {
        picker.setVisibility(android.view.View.GONE);
    }

    private void renderPicker() {
        pickerItems.removeAllViews();
        for (int i = 0; i < choices.size(); i++) {
            TextView row = new TextView(this);
            row.setText((i == choiceIndex ? "\u25b8 " : "   ") + choices.get(i));
            row.setTextSize(16);
            row.setPadding(8, 10, 8, 10);
            if (i == choiceIndex) {
                row.setTextColor(0xff06111f);
                row.setBackgroundColor(0xff6ea8fe);
            } else {
                row.setTextColor(0xffe9edf2);
            }
            pickerItems.addView(row);
        }
    }

    /** in station mode there is no Wi-Fi to join, so only the page code exists */
    private int codeCount() {
        return wifiPayload == null ? 1 : 2;
    }

    // --- the two ways of being reachable ------------------------------------

    /** Fn asks; it does not switch anything on its own. */
    private void askToSwitch() {
        String target = stationMode ? "HOTSPOT MODE" : "NETWORK MODE";
        String keep = stationMode ? "NETWORK MODE" : "HOTSPOT MODE";
        asking = 1;
        confirmTitle.setText("Change to " + target + "?");
        confirmHint.setText("centre  change        Fn  keep " + keep);
        confirmView.setVisibility(android.view.View.VISIBLE);
        platform.log("key: fn asks whether to change to " + target);
    }

    /** MENU asks too: the camera is easier to leave by accident than to restart. */
    private void askToLeave() {
        asking = 2;
        confirmTitle.setText("Leave Photo Transfer?");
        // the same key that asked the question answers it: no hunting for the
        // other one when the press was a mistake
        confirmHint.setText("centre  exit        MENU  stay");
        confirmView.setVisibility(android.view.View.VISIBLE);
        platform.log("key: menu asks about leaving");
    }

    private void hideConfirm() {
        asking = 0;
        confirmView.setVisibility(android.view.View.GONE);
    }

    private void switchMode() {
        stationMode = !stationMode;
        rememberMode();
        platform.log("mode: switched to " + (stationMode ? "network" : "hotspot"));
        applyMode();
    }

    /**
     * While developing, leaving the app turns the Wi-Fi off - correct in use, but
     * it also drops the adb-over-Wi-Fi link, so the next install has to be done
     * with a cable or after turning Wi-Fi back on from the camera's own menu.
     * A file on the card says "leave it on":
     *
     *     (no marker file: the dev routes answer whenever adb is enabled)
     */
    /** True when adb is enabled on this camera: the dev routes answer then. */
    void post(Runnable r) {
        runOnUiThread(r);
    }

    String devState() {
        return "{\"mode\":\"" + (stationMode ? "network" : "hotspot") + "\""
                + ",\"qrIndex\":" + qrIndex
                + ",\"codes\":" + codeCount()
                + ",\"addressKnown\":" + addressKnown
                + ",\"status\":\"" + status.getText() + "\""
                + ",\"asking\":" + asking + "}";
    }

    /** The SSID and key this camera hands out, so a laptop can join its own AP. */
    String devWifi() {
        String ssid = prefs.getString("ssid", "");
        String psk = prefs.getString("psk", "");
        return "{\"ssid\":\"" + phototransfer.Json.escape(ssid) + "\",\"psk\":\""
                + phototransfer.Json.escape(psk) + "\"}";
    }

    /**
     * @param revert seconds after which to switch back on its own, so a dev
     *        experiment on the hotspot side cannot strand the camera there
     */
    void devMode(String value, int revert) {
        if ("hotspot".equals(value) || "network".equals(value)) {
            boolean want = "network".equals(value);
            if (want != stationMode) {
                switchMode();
            }
            if (revert > 0) {
                ticker.removeCallbacks(revertToNetwork);
                ticker.postDelayed(revertToNetwork, revert * 1000L);
                platform.log("dev: returning to network mode in " + revert + "s");
            }
        } else if ("ask-mode".equals(value)) {
            askToSwitch();
        } else if ("ask-exit".equals(value)) {
            askToLeave();
        }
    }

    private final Runnable revertToNetwork = new Runnable() {
        public void run() {
            platform.log("dev: revert timer fired");
            if (stationMode) {
                return;
            }
            switchMode();
        }
    };

    void devStatus(String text) {
        if (text != null) {
            status.setText(text);
        }
    }

    void devPress(String key) {
        int scan;
        if ("fn".equals(key)) {
            scan = KeyMap.FN;
        } else if ("centre".equals(key)) {
            scan = KeyMap.CENTRE;
        } else if ("up".equals(key)) {
            scan = KeyMap.UP;
        } else if ("down".equals(key)) {
            scan = KeyMap.DOWN;
        } else if ("menu".equals(key)) {
            scan = KeyMap.MENU;
        } else {
            return;
        }
        if (scan == KeyMap.FN) {
            askToSwitch();
        } else if (confirmView.getVisibility() == android.view.View.VISIBLE) {
            if (scan == KeyMap.CENTRE) {
                int what = asking;
                hideConfirm();
                if (what == 2) {
                    finish();
                } else {
                    switchMode();
                }
            } else {
                hideConfirm();
            }
        } else if (stationMode && canRetrySearch && scan == KeyMap.CENTRE) {
            canRetrySearch = false;
            status.setText("looking again\u2026");
            applyMode();
        } else {
            qrIndex = codeCount() > 1 ? (qrIndex + 1) % codeCount() : 0;
            renderCode();
        }
    }

    /**
     * Are the dev routes worth answering? They drive the panel, dump thread
     * stacks and press keys from a browser, which is not something a camera
     * taking pictures should offer. There is no marker file any more: the honest
     * gate is the one somebody had to turn on deliberately for this kind of work
     * in the first place -- adb, which OpenMemories Tweak enables.
     */
    boolean devMode() {
        // Android's own ADB_ENABLED flag is not the signal on this body: Tweak
        // starts adbd directly, so the setting stays 0 while adb works perfectly.
        // Ask the daemon whether it is listening.
        java.net.Socket probe = new java.net.Socket();
        try {
            probe.connect(new java.net.InetSocketAddress("127.0.0.1", 5555), 250);
            return true;
        } catch (Throwable e) {
            return false;
        } finally {
            try {
                probe.close();
            } catch (java.io.IOException e) {
                // nothing to do
            }
        }
    }

    private void applyMode() {
        stopRadio();
        // in network mode the address is not ours to guess: blank until DHCP says
        addressKnown = false;
        pageUrl = urlFor(HOTSPOT_IP);
        ssid.setText("\u2026");
        password.setText("\u2026");
        qrUrl.setText(stationMode ? "" : pageUrl);
        hidePicker();
        wifiPayload = null;
        qrIndex = 0;
        qr.setImageBitmap(null);
        modeLine.setText(stationMode ? "NETWORK MODE" : "HOTSPOT MODE");
        netLabel.setText(stationMode ? "JOINING WI-FI" : "WI-FI TO JOIN");
        passLabel.setText(stationMode ? "ADDRESS" : "PASSWORD");

        platform.log("mode: " + (stationMode ? "network" : "hotspot"));
        if (stationMode) {
            status.setText("looking for a known Wi-Fi\u2026");
            qrLabel.setText("");
            layoutCodeBox();
            station = new StationWifi(this, platform, this, wifiAgent);
            station.start();
        } else {
            String ssid0 = prefs.getString("ssid", null);
            String psk0 = prefs.getString("psk", null);
            if (ssid0 != null && psk0 != null) {
                // The camera's Direct network is the same one every time: its name
                // and key are stored in the camera's settings, not generated per
                // session. So both codes can be on screen before the radio starts,
                // instead of the page looking broken for the first few seconds.
                status.setText("starting the camera's Wi-Fi\u2026");
                ssid.setText(ssid0);
                password.setText(psk0.length() == 0 ? "\u2026" : psk0);
                drawCodes(Qr.wifiPayload(ssid0, psk0));
            } else {
                status.setText("starting the camera's Wi-Fi\u2026");
            }
            hotspot = new DirectHotspot(this, platform, this, wifiAgent);
            hotspot.start();
        }
    }

    /**
     * The fingerprint of a session, so a bug report can be read before the
     * hundred lines above it: how much was served, how much of it failed, and
     * what the app was costing by the end.
     */
    private void logSessionEnd() {
        // even a session whose server never came up ended cleanly: leaving the
        // RUNNING marker behind would make the next start report a crash
        platform.setRunning(false);
        if (server == null) {
            return;
        }
        platform.log("session end: " + server.requests() + " requests, "
                + mb(server.bytesSent()) + " sent, " + server.failures() + " failed, peak "
                + server.peakConnections() + " connections, up "
                + (server.uptime() / 1000) + "s, heap " + heap());
    }

    private void stopRadio() {
        platform.log("radio: stopping (station=" + stationMode + ")");
        stopCaptiveDns();
        if (hotspot != null) {
            hotspot.stop();
            hotspot = null;
        }
        if (station != null) {
            station.stop();
            station = null;
        }
    }

    // --- hotspot events -----------------------------------------------------

    public void onReady(String network, String key) {
        platform.log("hotspot ready: " + network);
        boolean changed = !network.equals(prefs.getString("ssid", null))
                || !key.equals(prefs.getString("psk", null));
        if (changed) {
            prefs.edit().putString("ssid", network).putString("psk", key).commit();
        }
        reachable(HOTSPOT_IP, network, key.length() == 0 ? "\u2026" : key,
                "hotspot up, server down");
        reportLayout();
        layoutCodeBox();
        if (changed) {
            drawCodes(Qr.wifiPayload(network, key));
        }
    }

    /**
     * The two modes converge here: an address is known, so the page can be
     * reached and the DNS greeting can be offered. What differs is only what is
     * printed beside it.
     */
    private void reachable(String host, String network, String shown, String downNote) {
        ssid.setText(network);
        password.setText(shown);
        addressKnown = true;
        pageUrl = urlFor(host);
        qrUrl.setText(pageUrl);
        status.setText(serverStarted ? "ready \u00b7 scan the codes"
                : downNote + " (" + serverError + ")");
        startCaptiveDns(host);
    }

    /**
     * Once there is an address, try to become the phone's DNS: that is what
     * makes it offer "sign in to network" with the gallery behind it.
     */
    private void startCaptiveDns(String ip) {
        if (captiveDns != null || ip == null) {
            return;
        }
        try {
            captiveDns = PhotoTransfer.startCaptiveDns(platform, ip, 53);
        } catch (Throwable e) {
            platform.log("captive dns threw: " + e);
        }
    }

    private void stopCaptiveDns() {
        if (captiveDns != null) {
            captiveDns.stop();
            captiveDns = null;
        }
    }

    /** the hotspot's failures never have a useful retry */
    public void onFailed(String why) {
        onFailed(why, false);
    }

    public void onFailed(String why, boolean retry) {
        platform.log((stationMode ? "station failed: " : "hotspot failed: ") + why);
        canRetrySearch = stationMode && retry;
        // only offer the retry when retrying could actually change the answer
        status.setText(retry ? why + "\ncentre to try again" : why);
        qr.setImageBitmap(null);
        qrLabel.setText("no code");
    }

    public void onStation(boolean joined) {
        platform.log(joined ? "a device joined" : "a device left");
        if (joined) {
            status.setText("a device joined the Wi-Fi");
        } else if (serverStarted && !stationMode) {
            status.setText("waiting for a device\u2026");
        }
    }

    // --- station (existing Wi-Fi) events ------------------------------------

    public void onChoice(java.util.List<String> ssids) {
        showPicker(ssids);
    }

    public void onJoined(String network, String ip) {
        platform.log("joined " + network + " as " + ip + " (gateway " + gatewayOf() + ")");
        netLabel.setText("WI-FI");
        canRetrySearch = false;
        reachable(ip, network, ip, "on Wi-Fi, server down");
        // there is no Wi-Fi to join in this mode: only the link matters
        drawCodes(null);
    }

    private String gatewayOf() {
        StationWifi s = station;
        return s == null ? "?" : s.gateway();
    }

    // --- the codes ----------------------------------------------------------

    private void drawCodes(String wifi) {
        this.wifiPayload = wifi;
        renderCode();
    }

    /**
     * One code at a time, as large as the column allows. Which one is showing is
     * on the line above it, with the address when it is the page's code.
     */
    private void renderCode() {
        if (stationMode && !addressKnown) {
            qrLabel.setText("");
            qr.setImageBitmap(null);
            return;
        }
        String payload;
        String label;
        if (codeCount() == 1) {
            payload = pageUrl;
            label = "Scan to open the page";
        } else if (qrIndex == 0) {
            payload = wifiPayload;
            label = "1 of 2 \u00b7 Scan to join the Wi-Fi";
        } else {
            payload = pageUrl;
            label = "2 of 2 \u00b7 Scan to open";
        }
        qrLabel.setText(label);
        // only the page code has an address worth reading off the panel
        qrUrl.setVisibility(payload != null && payload.equals(pageUrl)
                ? View.VISIBLE : View.GONE);
        fixCodeAspect();
        if (payload.equals(shownPayload) && shownBitmap != null) {
            qr.setImageBitmap(shownBitmap);
            return;
        }
        try {
            Bitmap b = CodeImage.draw(Qr.of(payload));
            shownPayload = payload;
            shownBitmap = b;
            qr.setImageBitmap(b);
        } catch (Throwable e) {
            platform.log("qr failed: " + e);
            qr.setImageBitmap(null);
        }
    }

    // --- server -------------------------------------------------------------

    private void startServer() {
        for (int i = 0; i < PORTS.length; i++) {
            try {
                server = PhotoTransfer.start(platform, new DevKeys(MainActivity.this), PORTS[i]);
                port = server.port();
                serverStarted = true;
                serverError = null;
                return;
            } catch (Throwable e) {
                serverError = e.toString();
                platform.log("port " + PORTS[i] + " refused: " + serverError);
            }
        }
        serverStarted = false;
        platform.log("server FAILED on every port: " + serverError);
        status.setText("server failed: " + serverError);
    }

    private void stopServer() {
        platform.log("server: stopping");
        if (serverStarted && server != null) {
            server.stop();
        }
        server = null;
        serverStarted = false;
    }

    /**
     * The alpha6000's NFC is Sony's: it is read by the phone to launch Sony's
     * own app. Whether the Android subsystem can see the chip at all is worth
     * knowing before promising anything, so ask the device and write the answer
     * to the log.
     */
    private void probeNfc() {
        try {
            Class<?> cls = Class.forName("android.nfc.NfcAdapter");
            Object adapter = cls.getMethod("getDefaultAdapter", android.content.Context.class)
                    .invoke(null, this);
            if (adapter == null) {
                platform.log("nfc: no adapter — the chip is not exposed to apps on this body");
            } else {
                Object enabled = cls.getMethod("isEnabled").invoke(adapter);
                platform.log("nfc: adapter present, enabled=" + enabled + " — could be written to");
            }
        } catch (Throwable e) {
            platform.log("nfc: probe failed (" + e + ")");
        }
    }

    /**
     * Sony's specification for this body: a 3.0" *wide* TFT LCD, 921 600 dots —
     * "wide" being their word for 16:9 — driven by a 640 x 480 framebuffer, which
     * is 4:3. So the pixels are not square: one is (16/9)/(4/3) = 4/3 as wide as
     * it is tall. A square QR drawn square in pixels therefore reaches the eye as
     * a 4:3 rectangle, and a circle as an ellipse lying on its side.
     *
     * Hence: everything that has to *look* square on this panel is drawn taller
     * than it is wide by 4/3, and screenshots are stretched by the same factor.
     * Both come from the ratio, not from a measurement — a ruler across the glass
     * gives 66 x 37 mm, and 16:9 at 3.0" is 66.4 x 37.4 mm, which is as close as
     * a ruler gets. The ratio is exact; the measurement is not.
     */
    private static final float PANEL_ASPECT = 16f / 9f;
    private static final float GLASS_STRETCH = PANEL_ASPECT / (640f / 480f);

    private int tries;

    private void fixCodeAspect() {
        tries = 0;
        sizeCodeBox();
    }

    private void sizeCodeBox() {
        qr.post(new Runnable() {
            public void run() {
                View parent = (View) qr.getParent();
                int pw = parent == null ? 0 : parent.getWidth();
                int ph = parent == null ? 0 : parent.getHeight();
                if (pw <= 0 || ph <= 0) {
                    // not measured yet: try again shortly, and give up quietly
                    if (tries++ < 8) {
                        qr.postDelayed(new Runnable() {
                            public void run() {
                                sizeCodeBox();
                            }
                        }, 60);
                    }
                    return;
                }
                ViewGroup.LayoutParams lp = qr.getLayoutParams();
                int top = lp instanceof ViewGroup.MarginLayoutParams
                        ? ((ViewGroup.MarginLayoutParams) lp).topMargin : 0;
                View head = (View) qrLabel.getParent();
                int used = (head == null ? qrLabel.getHeight() : head.getHeight()) + top;
                int width = (int) ((ph - used) / GLASS_STRETCH);
                if (width > pw) {
                    width = pw;
                }
                if (width < 80) {
                    width = 80;
                }
                int height = (int) (width * GLASS_STRETCH);
                if (lp.width != width || lp.height != height) {
                    lp.width = width;
                    lp.height = height;
                    qr.setLayoutParams(lp);
                }
            }
        });
    }

    /** Same, but asked for at start-up so the box exists before any code does. */
    private void layoutCodeBox() {
        qr.post(new Runnable() {
            public void run() {
                fixCodeAspect();
            }
        });
    }

    private void reportLayout() {
        final android.view.View root = getWindow().getDecorView();
        root.post(new Runnable() {
            public void run() {
                android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
                platform.log("layout: screen " + dm.widthPixels + "x" + dm.heightPixels
                        + " density " + dm.density + " scaledDensity " + dm.scaledDensity
                        + " fontScale " + getResources().getConfiguration().fontScale);
                platform.log("layout: url '" + qrUrl.getText() + "' w=" + qrUrl.getWidth()
                        + " ssid '" + ssid.getText() + "' w=" + ssid.getWidth()
                        + " qr=" + qr.getWidth() + " root=" + root.getWidth() + "x" + root.getHeight());
            }
        });
    }

    private static String trace(Throwable e) {
        StringBuilder b = new StringBuilder();
        StackTraceElement[] st = e.getStackTrace();
        for (int i = 0; i < st.length && i < 6; i++) {
            b.append("    at ").append(st[i]).append('\n');
        }
        Throwable cause = e.getCause();
        if (cause != null) {
            b.append("  caused by ").append(cause).append('\n');
        }
        return b.toString();
    }

    // --- the LCD ------------------------------------------------------------

    private int ticks;

    /**
     * The camera's own battery gauge, if the Android subsystem reports it at all
     * — the log line says what it saw, so an unknown value is visible rather
     * than silently wrong.
     */
    private void readBattery() {
        try {
            Intent i = registerReceiver(null, new android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (i == null) {
                return;
            }
            int level = i.getIntExtra("level", -1);
            int scale = i.getIntExtra("scale", -1);
            int percent = (level >= 0 && scale > 0) ? (level * 100 / scale) : -1;
            if (percent != batteryPercent) {
                batteryPercent = percent;
                platform.log("battery: level " + level + "/" + scale + " -> " + percent + "%"
                        + " status " + i.getIntExtra("status", -1)
                        + " plugged " + i.getIntExtra("plugged", -1));
            }
        } catch (Throwable e) {
            platform.log("battery unreadable: " + e);
        }
    }

    private final Runnable tick = new Runnable() {
        public void run() {
            ticks++;
            if (ticks % 5 == 1) {
                readBattery();
            }
            renderFooter();
            updateDebug();
            ticker.postDelayed(this, 1000);
        }
    };

    private static String mb(long bytes) {
        if (bytes < 1024 * 1024) {
            return (bytes / 1024) + " kB";
        }
        return (bytes / (1024 * 1024)) + " MB";
    }

    // --- Sony broadcasts ----------------------------------------------------

    /** Keeps the camera from sleeping mid-transfer; "NORMAL" puts it back. */
    /**
     * Remember the mode where an update cannot take it away. Preferences are
     * the fast copy; PHOTOXFR/MODE.TXT is the one that survives being replaced
     * by a new APK, and it is written off the UI thread like everything else
     * that touches the card.
     */
    private void rememberMode() {
        prefs.edit().putBoolean("station", stationMode).commit();
        final String mode = stationMode ? "network" : "hotspot";
        if (mode.equals(cardMode)) {
            return;                 // nothing to write: the card already says this
        }
        cardMode = mode;
        if (wifiAgent == null) {
            platform.saveMode(mode);
            return;
        }
        wifiAgent.worker.post(new Runnable() {
            public void run() {
                platform.saveMode(mode);
            }
        });
    }

    /** The spare room under the address: what the camera is actually doing. */
    void showDebug(boolean on) {
        debugOn = on;
        dbg.setVisibility(on ? android.view.View.VISIBLE : android.view.View.GONE);
        platform.log("debug panel: " + (on ? "shown" : "hidden"));
        renderFooter();
        if (on) {
            updateDebug();
        }
    }

    void toggleDebug() {
        showDebug(!debugOn);
    }

    boolean debugShown() {
        return debugOn;
    }

    private void updateDebug() {
        if (!debugOn) {
            return;
        }
        dbgHeap.setText(heap());
        // the port and firmware do not deserve a row of their own: they never
        // change while the app runs, and the URL above the code already shows
        // the port
        dbgTitle.setText(server == null
                ? "DEBUG"
                : "DEBUG  \u00b7  " + port + "  \u00b7  fw " + platform.firmware());
        if (server == null) {
            dbgRequests.setText("\u2014");
            dbgActive.setText("\u2014");
            dbgLast.setText("\u2014");
            dbgCard.setText("\u2014");
            dbgUptime.setText("\u2014");
            return;
        }
        long sent = server.bytesSent();
        String size = sent < 1024 * 1024
                ? (sent / 1024) + " kB"
                : (sent / 1024 / 1024) + " MB";
        dbgRequests.setText(server.requests() + "  \u00b7  " + size + " sent");
        // "active" is requests being served right now: one response per
        // connection, so it is also how many of the slots are busy
        dbgActive.setText(server.activeConnections() + " of " + platform.maxConnections());
        // the single most useful line when the page feels stuck: is the phone
        // asking for anything, and what did the camera answer
        // "GET /api/thumb 200 8ms" does not fit at this size, and the method and a
        // 200 are the parts that never change: the path is the fact, the status
        // only matters when it is not OK
        String last = server.lastRequest();
        int space = last.indexOf(' ');
        String path = space < 0 ? last : last.substring(space + 1);
        int status = server.lastStatus();
        dbgLast.setText(path
                + (status == 200 || status == 0 ? "" : " " + status)
                + " " + server.lastMilliseconds() + "ms");
        dbgCard.setText(platform.lastWalkFiles() < 0
                ? "not read yet"
                : platform.lastWalkFiles() + " files  \u00b7  " + platform.lastWalkMs() + " ms");
        long up = server.uptime() / 1000;
        // the server's life, not the camera's: it starts when this app does
        dbgUptime.setText(String.format("%02d:%02d:%02d",
                up / 3600, (up / 60) % 60, up % 60));
    }

    /**
     * Dalvik heap in megabytes, used of max. On a 2.3 device with a few hundred
     * MB of RAM this is the number that explains a slow page or an app that gets
     * killed in the background, and it costs nothing to read.
     */
    private static String heap() {
        try {
            Runtime r = Runtime.getRuntime();
            long used = r.totalMemory() - r.freeMemory();
            long max = r.maxMemory();
            if (max <= 0) {
                return (used / (1024 * 1024)) + " MB used";
            }
            return String.format(java.util.Locale.US, "%.1f / %d MB",
                    used / (1024.0 * 1024.0), max / (1024 * 1024));
        } catch (Throwable e) {
            return "\u2014";
        }
    }

    /**
     * The bottom line, and the only place the battery number appears: an
     * unlabelled "68%" on a camera panel could be anything from free space to a
     * exposure step, so it says BAT.
     */
    /**
     * One quiet line of hints, with the battery at the end where a camera puts
     * it. The debug panel's key is not advertised: whoever wants it knows, and
     * "AEL debug" on every camera's panel is noise for everyone else.
     */
    private void renderFooter() {
        String battery = batteryPercent >= 0 ? "BAT " + batteryPercent + "%" : "BAT \u2014";
        footer.setText("Fn changes mode  \u00b7  MENU exits  \u00b7  " + battery);
    }

    private void setAutoPowerOff(boolean enable) {
        try {
            Intent intent = new Intent();
            intent.setAction(APO_ACTION);
            intent.putExtra("apo_info", enable ? "APO/NORMAL" : "APO/NO");
            sendBroadcast(intent);
        } catch (Throwable e) {
            platform.log("auto power off broadcast failed: " + e);
        }
    }

    /** Tells the camera framework which app is in front (it pauses others). */
    private void notifyAppInfo() {
        try {
            Intent intent = new Intent(APP_INFO_ACTION);
            intent.putExtra("package_name", getComponentName().getPackageName());
            intent.putExtra("class_name", getComponentName().getClassName());
            sendBroadcast(intent);
        } catch (Throwable e) {
            platform.log("app info broadcast failed: " + e);
        }
    }
}
