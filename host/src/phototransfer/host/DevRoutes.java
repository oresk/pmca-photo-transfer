package phototransfer.host;

import phototransfer.HttpRequest;
import phototransfer.Response;
import phototransfer.Router;
import phototransfer.Server;

/**
 * Dev-only endpoints the page (or curl) can drive, so UI states can be provoked
 * without a camera:
 *
 *   GET /__dev/state                       what the simulator is doing
 *   GET /__dev/scenario?name=empty|ok|fail|slow|fast|latency&ms=
 */
final class DevRoutes implements Router.Extra {

    private final HostPlatform platform;
    private volatile Server server;

    DevRoutes(HostPlatform platform) {
        this.platform = platform;
    }

    void attach(Server server) {
        this.server = server;
    }

    public Response route(HttpRequest req) {
        String path = req.path;

        if (path.equals("/__dev/state")) {
            return Response.json("{"
                    + "\"model\":" + phototransfer.Json.str(platform.model())
                    + ",\"emptyCard\":" + platform.emptyCard
                    + ",\"failing\":" + platform.failing
                    + ",\"kbps\":" + platform.kbps
                    + ",\"latencyMs\":" + platform.latencyMs
                    + ",\"requests\":" + (server == null ? 0 : server.requests())
                    + ",\"bytesSent\":" + (server == null ? 0 : server.bytesSent())
                    + ",\"uptimeMs\":" + (server == null ? 0 : server.uptime())
                    + "}");
        }

        if (path.equals("/__dev/qr")) {
            // the exact code the camera's LCD will show, so it can be scanned
            // from this machine before the app ever runs on a camera
            String ssid = req.query("ssid");
            String pass = req.query("pass");
            if (ssid == null || ssid.length() == 0) {
                ssid = "DIRECT-ab12:ILCE-6000";
                pass = "4f8k2m9q";
            }
            String payload = phototransfer.Qr.wifiPayload(ssid, pass == null ? "" : pass);
            phototransfer.Qr qr = phototransfer.Qr.of(payload);
            return Response.text("image/svg+xml; charset=utf-8", qr.toSvg(10, 4))
                    .header("X-Qr-Payload", payload)
                    .header("X-Qr-Modules", String.valueOf(qr.size()));
        }

        if (path.equals("/__dev/scenario")) {
            String name = req.query("name");
            if ("empty".equals(name)) {
                platform.emptyCard = true;
            } else if ("ok".equals(name) || "reset".equals(name)) {
                platform.emptyCard = false;
                platform.failing = false;
                platform.kbps = 8000;
                platform.latencyMs = 60;
            } else if ("fail".equals(name)) {
                platform.failing = true;
            } else if ("slow".equals(name)) {
                platform.kbps = 200;
            } else if ("fast".equals(name)) {
                platform.kbps = 0;
            } else if ("latency".equals(name)) {
                platform.latencyMs = (int) req.queryLong("ms", 400);
            }
            platform.log("scenario -> " + name);
            return Response.json("{\"scenario\":" + phototransfer.Json.str(name)
                    + ",\"emptyCard\":" + platform.emptyCard
                    + ",\"failing\":" + platform.failing
                    + ",\"kbps\":" + platform.kbps
                    + ",\"latencyMs\":" + platform.latencyMs + "}");
        }

        return null;
    }
}
