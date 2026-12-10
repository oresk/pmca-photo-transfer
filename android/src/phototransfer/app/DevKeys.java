package phototransfer.app;

import phototransfer.HttpRequest;
import phototransfer.Response;
import phototransfer.Router;

/**
 * Dev-only routes on the camera's own server, so the LCD can be driven from a
 * laptop while the app is on the panel. Only answers while adb is enabled on the
 * camera, which is a deliberate thing somebody had to do on a body meant for
 * development, so a camera being used for pictures never exposes them.
 *
 *   GET /__dev/state            where the panel is right now
 *   GET /__dev/mode?value=...   hotspot | network | ask-mode | ask-exit
 *   GET /__dev/press?key=...    fn | centre | up | down | menu
 *   GET /__dev/debug?on=0|1     open/close the debug panel (toggle when unset)
 *   GET /__dev/crash            throw on the UI thread, to test the crash handler
 *   GET /__dev/threads          every thread's stack, as text (when the panel
 *                               stops reacting, this is the only way in)
 */
final class DevKeys implements Router.Extra {

    private final MainActivity app;

    DevKeys(MainActivity app) {
        this.app = app;
    }

    public Response route(HttpRequest req) {
        String path = req.path;
        if (!app.devMode()) {
            return null;            // not a dev camera: let the router say 404
        }
        if (path.equals("/__dev/state")) {
            return Response.json(app.devState());
        }
        if (path.equals("/__dev/wifi")) {
            return Response.json(app.devWifi());
        }
        if (path.equals("/__dev/debug")) {
            // the debug panel's toggle, reachable before the AEL scan code has
            // been measured on a body (and handy for screenshots)
            final String on = req.query("on");
            app.post(new Runnable() {
                public void run() {
                    if ("toggle".equals(on) || on == null) {
                        app.toggleDebug();
                    } else {
                        app.showDebug("1".equals(on) || "true".equals(on));
                    }
                }
            });
            return Response.json("{\"debug\":\"" + (on == null ? "toggle" : on) + "\"}");
        }
        if (path.equals("/__dev/crash")) {
            // the only way to test the crash handler without waiting for a real
            // bug: throw on the UI thread, read the card log back afterwards
            app.post(new Runnable() {
                public void run() {
                    throw new IllegalStateException("crash on request (/__dev/crash)");
                }
            });
            return Response.json("{\"crash\":\"on its way\"}");
        }
        if (path.equals("/__dev/threads")) {
            // A frozen UI thread cannot log, and there is no root shell on this
            // body to send SIGQUIT to, so the frozen process hands out its own
            // stacks while its server threads are still able to answer.
            StringBuilder out = new StringBuilder();
            java.util.Map<Thread, StackTraceElement[]> all =
                    Thread.getAllStackTraces();
            for (java.util.Map.Entry<Thread, StackTraceElement[]> e : all.entrySet()) {
                Thread t = e.getKey();
                out.append('"').append(t.getName()).append('"')
                        .append(t == app.getMainLooper().getThread() ? "  <-- UI" : "")
                        .append(t.getState() == null ? "" : "  " + t.getState())
                        .append('\n');
                StackTraceElement[] frames = e.getValue();
                for (int i = 0; i < frames.length; i++) {
                    out.append("    at ").append(frames[i]).append('\n');
                }
                out.append('\n');
            }
            return Response.text("text/plain; charset=utf-8", out.toString());
        }
        if (path.equals("/__dev/mode")) {
            final String value = req.query("value");
            final int revert = (int) req.queryLong("revert", 0);
            app.post(new Runnable() {
                public void run() {
                    app.devMode(value, revert);
                }
            });
            return Response.json("{\"mode\":\"" + (value == null ? "" : value)
                    + "\",\"revert\":" + revert + "}");
        }
        if (path.equals("/__dev/status")) {
            final String text = req.query("text");
            app.post(new Runnable() {
                public void run() {
                    app.devStatus(text);
                }
            });
            return Response.json("{\"status\":\"" + (text == null ? "" : text) + "\"}");
        }
        if (path.equals("/__dev/press")) {
            final String key = req.query("key");
            app.post(new Runnable() {
                public void run() {
                    app.devPress(key);
                }
            });
            return Response.json("{\"pressed\":\"" + (key == null ? "" : key) + "\"}");
        }
        return null;
    }
}
