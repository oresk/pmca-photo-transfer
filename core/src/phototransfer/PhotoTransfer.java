package phototransfer;

import java.io.IOException;

/** Entry point shared by the camera app and the host simulator. */
public final class PhotoTransfer {

    private PhotoTransfer() {
    }

    public static Server start(Platform platform, Router.Extra extra, int port) throws IOException {
        Router router = new Router(platform, extra);
        Server server = new Server(platform, router, port);
        server.start();
        router.setPort(server.port());
        return server;
    }

    /**
     * Turns the camera into a captive portal: every DNS name resolves to
     * {@code ip}, and the HTTP side answers foreign Host headers with a redirect
     * to the page. Only worth starting once the camera's own address is known.
     *
     * Best effort by design — an ordinary Android app cannot bind port 53, and
     * that is exactly the thing worth finding out on the body rather than
     * assuming.
     */
    public static CaptiveDns startCaptiveDns(Platform platform, String ip, int port) {
        return CaptiveDns.start(platform, port, ip);
    }
}
