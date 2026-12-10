package phototransfer.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.wifi.WifiManager;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

/**
 * The camera's own Wi-Fi Direct access point ("Direct" mode) — the network the
 * phone joins. Sony's DirectManager is an ordinary system service on the
 * camera, so all of it is reachable by reflection: no compile-time Sony API,
 * and every call fails soft with something to show on the LCD.
 *
 * Sequence (the one PMCADemo uses, and the one the camera's own smartphone
 * features use): Wi-Fi on -> setDirectEnabled(true) -> wait for the "direct
 * enabled" broadcast -> startGo(last configuration) -> read SSID and key out of
 * the group-created broadcast.
 */
final class DirectHotspot {

    interface Listener {
        void onReady(String ssid, String password);

        void onFailed(String why);

        void onStation(boolean joined);
    }

    private static final long START_TIMEOUT_MS = 30000;

    private final Context context;
    private final Listener listener;
    private final AppPlatform platform;
    private final WifiAgent agent;
    private final android.os.Handler handler;

    private Object directManager;
    private WifiManager wifi;
    private BroadcastReceiver receiver;
    private boolean running;

    // Sony constants, looked up once, so a body without them fails cleanly
    private String ACTION_STATE;
    private String ACTION_GROUP_OK;
    private String ACTION_GROUP_FAIL;
    private String ACTION_STA_ON;
    private String ACTION_STA_OFF;
    private String EXTRA_STATE;
    private String EXTRA_CONFIG;
    private String EXTRA_STA;
    private int STATE_ENABLED = -1;

    DirectHotspot(Context context, AppPlatform platform, Listener listener, WifiAgent agent) {
        this.context = context;
        this.platform = platform;
        this.listener = listener;
        this.agent = agent;
        this.handler = agent.worker;
    }

    // the listener owns Views: always answer on the UI thread
    private void tellReady(final String ssid, final String password) {
        agent.ui(new Runnable() {
            public void run() {
                listener.onReady(ssid, password);
            }
        });
    }

    private void tellFailed(final String why) {
        agent.ui(new Runnable() {
            public void run() {
                tellFailed(why);
            }
        });
    }

    private void tellStation(final boolean joined) {
        agent.ui(new Runnable() {
            public void run() {
                listener.onStation(joined);
            }
        });
    }

    void start() {
        if (running) {
            return;
        }
        handler.post(new Runnable() {
            public void run() {
                begin();
            }
        });
    }

    /** Runs on the Wi-Fi thread: Sony's DirectManager is asked nothing from the UI. */
    private void begin() {
        try {
            Class<?> dm = Class.forName("com.sony.wifi.direct.DirectManager");
            Object serviceName = fieldValue(dm, null, "WIFI_DIRECT_SERVICE");
            directManager = context.getSystemService((String) serviceName);
            if (directManager == null) {
                tellFailed("This camera has no Wi-Fi Direct service");
                return;
            }
            ACTION_STATE = (String) fieldValue(dm, null, "DIRECT_STATE_CHANGED_ACTION");
            ACTION_GROUP_OK = (String) fieldValue(dm, null, "GROUP_CREATE_SUCCESS_ACTION");
            ACTION_GROUP_FAIL = (String) fieldValue(dm, null, "GROUP_CREATE_FAILURE_ACTION");
            ACTION_STA_ON = (String) fieldValue(dm, null, "STA_CONNECTED_ACTION");
            ACTION_STA_OFF = (String) fieldValue(dm, null, "STA_DISCONNECTED_ACTION");
            EXTRA_STATE = (String) fieldValue(dm, null, "EXTRA_DIRECT_STATE");
            EXTRA_CONFIG = (String) fieldValue(dm, null, "EXTRA_DIRECT_CONFIG");
            EXTRA_STA = (String) fieldValue(dm, null, "EXTRA_STA_ADDR");
            Object enabled = fieldValue(dm, null, "DIRECT_STATE_ENABLED");
            STATE_ENABLED = enabled instanceof Integer ? ((Integer) enabled).intValue() : -1;
        } catch (Throwable e) {
            tellFailed("Cannot reach Wi-Fi Direct: " + e);
            return;
        }

        register();

        wifi = (WifiManager) context.getSystemService(Context.WIFI_SERVICE);
        if (wifi != null && !wifi.isWifiEnabled()) {
            wifi.setWifiEnabled(true);
        }
        running = true;
        try {
            directManager.getClass().getMethod("setDirectEnabled", boolean.class)
                    .invoke(directManager, Boolean.TRUE);
        } catch (Throwable e) {
            fail("setDirectEnabled failed: " + e);
            return;
        }
        // if the broadcast never comes (no Wi-Fi hardware, airplane mode), say so
        handler.postDelayed(new Runnable() {
            public void run() {
                if (running && !ready) {
                    fail("Wi-Fi did not come up after 30 s — is Airplane Mode on?");
                }
            }
        }, START_TIMEOUT_MS);
    }

    private volatile boolean ready;

    void stop() {
        if (!running) {
            return;
        }
        running = false;
        ready = false;
        handler.post(new Runnable() {
            public void run() {
                try {
                    unregister();
                } catch (Throwable e) {
                    // ignore
                }
                try {
                    if (directManager != null) {
                        directManager.getClass().getMethod("setDirectEnabled", boolean.class)
                                .invoke(directManager, Boolean.FALSE);
                    }
                } catch (Throwable e) {
                    platform.log("setDirectEnabled(false) failed: " + e);
                }
                // the radio stays on: station mode needs it next, and this body
                // will not let an app switch it back on once it is down
            }
        });
    }

    // --- broadcasts ---------------------------------------------------------

    private void register() {
        receiver = new BroadcastReceiver() {
            public void onReceive(Context c, Intent intent) {
                String action = intent.getAction();
                if (action.equals(ACTION_STATE)) {
                    int state = intent.getIntExtra(EXTRA_STATE, -1);
                    if (state == STATE_ENABLED) {
                        startGroup();
                    }
                } else if (action.equals(ACTION_GROUP_OK)) {
                    Object config = intent.getParcelableExtra(EXTRA_CONFIG);
                    groupCreated(config);
                } else if (action.equals(ACTION_GROUP_FAIL)) {
                    fail("The camera refused to create the hotspot");
                } else if (action.equals(ACTION_STA_ON)) {
                    tellStation(true);
                } else if (action.equals(ACTION_STA_OFF)) {
                    tellStation(false);
                }
            }
        };
        IntentFilter filter = new IntentFilter();
        filter.addAction(ACTION_STATE);
        filter.addAction(ACTION_GROUP_OK);
        filter.addAction(ACTION_GROUP_FAIL);
        filter.addAction(ACTION_STA_ON);
        filter.addAction(ACTION_STA_OFF);
        // delivered on the Wi-Fi thread, so startGroup()/groupCreated() do their
        // reflection calls there and not on the thread drawing the panel
        context.registerReceiver(receiver, filter, null, handler);
    }

    private void unregister() {
        if (receiver != null) {
            context.unregisterReceiver(receiver);
            receiver = null;
        }
    }

    @SuppressWarnings("unchecked")
    private void startGroup() {
        try {
            Method getConfigurations = directManager.getClass().getMethod("getConfigurations");
            List<Object> configurations = (List<Object>) getConfigurations.invoke(directManager);
            if (configurations == null || configurations.isEmpty()) {
                fail("This camera has no saved Direct network");
                return;
            }
            Object last = configurations.get(configurations.size() - 1);
            Object networkId = call(last, "getNetworkId");
            Method startGo = directManager.getClass().getMethod("startGo", int.class);
            startGo.invoke(directManager, networkId);
        } catch (Throwable e) {
            fail("startGo failed: " + e);
        }
    }

    private void groupCreated(Object configuration) {
        if (configuration == null) {
            fail("The camera created the hotspot but reported no details");
            return;
        }
        try {
            String ssid = String.valueOf(call(configuration, "getSsid"));
            String password = String.valueOf(call(configuration, "getPreSharedKey"));
            if (ssid == null || ssid.length() == 0) {
                fail("The hotspot has no name");
                return;
            }
            ready = true;
            tellReady(ssid, password == null ? "" : password);
        } catch (Throwable e) {
            fail("Cannot read the hotspot name: " + e);
        }
    }

    private void fail(String why) {
        ready = false;
        platform.log("hotspot: " + why);
        tellFailed(why);
    }

    private Object call(Object target, String method) throws Exception {
        return target.getClass().getMethod(method).invoke(target);
    }

    private Object fieldValue(Class<?> cls, Object instance, String name) throws Exception {
        Field f = cls.getField(name);
        return f.get(instance);
    }
}
