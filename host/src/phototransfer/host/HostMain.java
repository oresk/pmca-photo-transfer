package phototransfer.host;

import phototransfer.CardIndex;
import phototransfer.Preview;
import phototransfer.Router;
import phototransfer.Server;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;

/**
 * The simulator: runs the camera's real transfer code on a plain JVM against a
 * folder shaped like a memory card, over a link throttled to the camera's
 * actual Wi-Fi speed. This is the development loop.
 *
 *   tools/run-host.sh                      serve cards/dev on http://localhost:8080
 *   tools/run-host.sh --kbps 0             no throttling (for UI work)
 *   tools/run-host.sh --card cards/dev --port 8081
 *   tools/run-host.sh --check              print the index and dump every preview
 */
public final class HostMain {

    public static void main(String[] args) throws Exception {
        File card = new File("cards/dev");
        File web = new File("web");
        int port = 8080;
        int kbps = 8000;
        int latency = 60;
        String model = "ILCE-6000";
        String firmware = "3.21";
        boolean check = false;
        int dnsPort = 0;
        String dnsIp = "127.0.0.1";
        File dumpDir = new File("out/previews");

        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if (a.equals("--card")) {
                card = new File(args[++i]);
            } else if (a.equals("--web")) {
                web = new File(args[++i]);
            } else if (a.equals("--port")) {
                port = Integer.parseInt(args[++i]);
            } else if (a.equals("--kbps")) {
                kbps = Integer.parseInt(args[++i]);
            } else if (a.equals("--latency")) {
                latency = Integer.parseInt(args[++i]);
            } else if (a.equals("--model")) {
                model = args[++i];
            } else if (a.equals("--fw")) {
                firmware = args[++i];
            } else if (a.equals("--qr")) {
                qr(args.length > i + 1 && !args[i + 1].startsWith("--") ? args[++i] : "");
                return;
            } else if (a.equals("--captive-dns")) {
                dnsPort = Integer.parseInt(args[++i]);
            } else if (a.equals("--dns-ip")) {
                dnsIp = args[++i];
            } else if (a.equals("--check")) {
                check = true;
            } else if (a.equals("--dump")) {
                dumpDir = new File(args[++i]);
            } else if (a.equals("--help") || a.equals("-h")) {
                usage();
                return;
            } else {
                System.err.println("unknown argument: " + a);
                usage();
                System.exit(2);
            }
        }

        if (!card.isDirectory()) {
            System.err.println("no card at " + card.getAbsolutePath()
                    + "\nrun: tools/make-fake-card.py --out " + card.getPath());
            System.exit(1);
        }

        if (check) {
            check(card, dumpDir);
            return;
        }

        HostPlatform platform = new HostPlatform(card, web, model, firmware, kbps, latency);
        if (dnsPort > 0) {
            // what the camera tries on port 53; here it can be tested with dig
            phototransfer.CaptiveDns.start(platform, dnsPort, dnsIp);
        }
        DevRoutes dev = new DevRoutes(platform);
        Router router = new Router(platform, dev);
        Server server = new Server(platform, router, port);
        dev.attach(server);
        server.start();

        SimpleDateFormat clock = new SimpleDateFormat("HH:mm:ss");
        System.out.println();
        System.out.println("  phototransfer host simulator  ·  " + model + " fw " + firmware);
        System.out.println("  card    " + card.getAbsolutePath());
        System.out.println("  web     " + web.getAbsolutePath());
        System.out.println("  link    " + (kbps <= 0 ? "unlimited" : kbps / 1000 + " MB/s")
                + ", " + latency + " ms");
        System.out.println();
        System.out.println("  open    http://localhost:" + server.port() + "/");
        System.out.println("  phone   http://" + localAddress() + ":" + server.port() + "/");
        System.out.println("  state   http://localhost:" + server.port() + "/__dev/state");
        if (dnsPort > 0) {
            System.out.println("  dns     every name -> " + dnsIp
                    + "  (dig @127.0.0.1 -p " + dnsPort + " anything.example)");
        }
        System.out.println("  started " + clock.format(new Date()));
        System.out.println();
    }

    /**
     * Render the camera's join QR to a PNG and print the payload: what the LCD
     * will show, so the code can be scanned (and proven) before touching the
     * camera.  tools/run-host.sh --qr "DIRECT-abc:ILCE-6000" "12345678"
     */
    private static void qr(String payload) throws IOException {
        if (payload == null || payload.length() == 0) {
            payload = phototransfer.Qr.wifiPayload("DIRECT-ab12:ILCE-6000", "4f8k2m9q");
        }
        phototransfer.Qr qr = phototransfer.Qr.of(payload);
        File out = new File("out/qr.pbm");
        out.getParentFile().mkdirs();
        FileOutputStream f = new FileOutputStream(out);
        try {
            f.write(qr.toPbm(8, 4));
        } finally {
            f.close();
        }
        System.out.println("payload  " + payload);
        System.out.println("modules  " + qr.size() + "x" + qr.size());
        System.out.println("written  " + out.getAbsolutePath());
        System.out.println("\n  convert out/qr.pbm out/qr.png   # or open the pbm directly");
    }

    /** Print what the camera code sees, and what it can pull out of each file. */
    private static void check(File card, File dump) throws IOException {
        List<CardIndex.Item> items = CardIndex.list(card);
        SimpleDateFormat when = new SimpleDateFormat("yyyy-MM-dd HH:mm");
        System.out.println(items.size() + " items on " + card.getAbsolutePath());
        System.out.printf("%-42s %8s %-4s %-16s %-6s %s%n",
                "path", "size", "kind", "modified", "orient", "preview / thumb");
        if (!dump.isDirectory() && !dump.mkdirs()) {
            System.err.println("cannot create " + dump);
        }
        int ok = 0;
        int bad = 0;
        for (int i = 0; i < items.size(); i++) {
            CardIndex.Item it = items.get(i);
            File f = new File(card, it.path.replace('/', File.separatorChar));
            String large = "-";
            String small = "-";
            String orient = "-";
            try {
                Preview p = Preview.of(f, it.kind, "large");
                orient = String.valueOf(p.orientation);
                large = describe(p, f, it, dump, "large");
                ok++;
            } catch (Exception e) {
                large = "none (" + e.getMessage() + ")";
                bad++;
            }
            try {
                Preview p = Preview.of(f, it.kind, "small");
                small = describe(p, f, it, dump, "small");
            } catch (Exception e) {
                small = "none (" + e.getMessage() + ")";
            }
            System.out.printf("%-42s %6.1fM %-4s %-16s %-6s %s / %s%n",
                    it.path, it.size / 1e6, it.kind, when.format(new Date(it.modified)),
                    orient, large, small);
        }
        System.out.println();
        System.out.println(ok + " files gave a large preview, " + bad + " did not (expected for .MTS)");
        System.out.println("dumped into " + dump.getAbsolutePath());
    }

    private static String describe(Preview p, File src, CardIndex.Item it, File dump, String which) {
        try {
            String base = it.path.replace('/', '_').replace('.', '_') + "." + which + ".jpg";
            File out = new File(dump, base);
            if (p.file != null) {
                return "file " + (p.file.length() / 1024) + "K";
            }
            FileOutputStream o = new FileOutputStream(out);
            try {
                o.write(p.data);
            } finally {
                o.close();
            }
            return (p.data.length / 1024) + "K";
        } catch (IOException e) {
            return "write failed";
        }
    }

    private static String localAddress() {
        try {
            java.util.Enumeration<java.net.NetworkInterface> nifs =
                    java.net.NetworkInterface.getNetworkInterfaces();
            while (nifs.hasMoreElements()) {
                java.net.NetworkInterface nif = nifs.nextElement();
                if (!nif.isUp() || nif.isLoopback()) {
                    continue;
                }
                java.util.Enumeration<java.net.InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    java.net.InetAddress a = addrs.nextElement();
                    if (a.getAddress().length == 4) {
                        return a.getHostAddress();
                    }
                }
            }
        } catch (Exception e) {
            // fall through
        }
        return "localhost";
    }

    private static void usage() {
        System.out.println("usage: run-host.sh [options]");
        System.out.println("  --card DIR      folder shaped like a memory card   (cards/dev)");
        System.out.println("  --web DIR       the web UI assets                  (web)");
        System.out.println("  --port N        listen port                        (8080)");
        System.out.println("  --kbps N        link speed, 0 = unlimited          (8000)");
        System.out.println("  --latency MS    one-way latency                    (60)");
        System.out.println("  --model STR     what /api/info reports             (ILCE-6000)");
        System.out.println("  --fw STR        firmware string                    (3.21)");
        System.out.println("  --check         print the card index, dump previews");
        System.out.println("  --dump DIR      where --check writes              (out/previews)");
    }
}
