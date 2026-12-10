package phototransfer;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Enumeration;

/**
 * Answers every DNS question with the camera's own address, which is what turns
 * the camera into a "captive portal": join its Wi-Fi, and the phone's own
 * connectivity check resolves (to us), gets an HTTP redirect (to us), and the
 * system offers to open the page — exactly like a hotel network asking you to
 * sign in.
 *
 * The catch is port 53. An ordinary Android app cannot bind a port below 1024,
 * so on the camera this may simply fail; that is why it fails soft and says so
 * in the log rather than being assumed to work.
 */
public final class CaptiveDns implements Runnable {

    private final DatagramSocket socket;
    private final byte[] answerIp;
    private final Platform platform;
    private volatile boolean running = true;

    private CaptiveDns(DatagramSocket socket, byte[] answerIp, Platform platform) {
        this.socket = socket;
        this.answerIp = answerIp;
        this.platform = platform;
    }

    /**
     * @return the running responder, or null when the port cannot be bound
     *         (which is the expected outcome on an unprivileged Android app)
     */
    public static CaptiveDns start(Platform platform, int port, String ip) {
        DatagramSocket socket = null;
        try {
            InetAddress address = InetAddress.getByName(ip);
            // bind every interface: the phone may reach us on p2p0, wlan0 or a
            // hotspot interface, and which one it is does not matter here
            socket = new DatagramSocket(port);
            CaptiveDns dns = new CaptiveDns(socket, address.getAddress(), platform);
            Thread t = new Thread(dns, "phototransfer-dns");
            t.setDaemon(true);
            t.start();
            platform.log("captive dns: answering every name with " + ip + " on port " + port);
            return dns;
        } catch (Throwable e) {
            platform.log("captive dns: not available on port " + port + " (" + e + ")");
            if (socket != null) {
                socket.close();
            }
            return null;
        }
    }

    public void stop() {
        running = false;
        socket.close();
    }

    public void run() {
        byte[] buf = new byte[512];
        while (running) {
            try {
                DatagramPacket in = new DatagramPacket(buf, buf.length);
                socket.receive(in);
                byte[] response = answer(buf, in.getLength(), answerIp);
                if (response != null) {
                    socket.send(new DatagramPacket(response, response.length, in.getAddress(), in.getPort()));
                }
            } catch (Throwable e) {
                if (!running) {
                    return;
                }
                // a malformed packet is not a reason to die
            }
        }
    }

    /**
     * Build a reply to a standard query: same id, one question echoed, one A
     * record pointing at us. Anything that is not a normal single-question
     * query gets its header back with RCODE 1 (format error) or an empty answer.
     */
    static byte[] answer(byte[] query, int length, byte[] ip) {
        if (length < 12) {
            return null;
        }
        int flags = ((query[2] & 0xff) << 8) | (query[3] & 0xff);
        if ((flags & 0x8000) != 0) {
            return null; // it is already a response
        }
        int qdCount = ((query[4] & 0xff) << 8) | (query[5] & 0xff);

        // walk the first question's name
        int p = 12;
        while (p < length && query[p] != 0) {
            int label = query[p] & 0xff;
            if (label > 63) {
                return null; // compression pointer in a question: nothing to do
            }
            p += label + 1;
        }
        if (p + 5 > length) {
            return null;
        }
        p++; // the root label
        int qtype = ((query[p] & 0xff) << 8) | (query[p + 1] & 0xff);
        int qEnd = p + 4;

        boolean wantsA = (qtype == 1 || qtype == 255) && qdCount >= 1;
        int answers = wantsA ? 1 : 0;

        byte[] out = new byte[qEnd + (wantsA ? 16 : 0)];

        out[0] = query[0];                      // same transaction id
        out[1] = query[1];
        out[2] = (byte) 0x81;                   // response, recursion available
        out[3] = (byte) (wantsA ? 0x80 : 0x83);  // no error, or name error
        out[4] = 0;                             // QDCOUNT 1
        out[5] = 1;
        out[6] = 0;                             // ANCOUNT
        out[7] = (byte) (wantsA ? 1 : 0);
        out[8] = 0;                             // NSCOUNT, ARCOUNT
        out[9] = 0;
        out[10] = 0;
        out[11] = 0;

        // the question, echoed back verbatim
        System.arraycopy(query, 12, out, 12, qEnd - 12);

        if (wantsA) {
            int at = qEnd;                      // exactly 16 bytes: name, type,
            out[at++] = (byte) 0xc0;            // class, ttl, rdlength, address
            out[at++] = 0x0c;                   // pointer to the question's name
            out[at++] = 0x00;                   // type A
            out[at++] = 0x01;
            out[at++] = 0x00;                   // class IN
            out[at++] = 0x01;
            out[at++] = 0x00;                   // ttl 60
            out[at++] = 0x00;
            out[at++] = 0x00;
            out[at++] = 0x3c;
            out[at++] = 0x00;                   // rdlength 4
            out[at++] = 0x04;
            out[at++] = ip[0];
            out[at++] = ip[1];
            out[at++] = ip[2];
            out[at++] = ip[3];
        }

        return out;
    }

    /** The first non-loopback IPv4 address: our address on the camera's network. */
    public static String localAddress() {
        try {
            Enumeration<NetworkInterface> nifs = NetworkInterface.getNetworkInterfaces();
            while (nifs != null && nifs.hasMoreElements()) {
                NetworkInterface nif = nifs.nextElement();
                if (!nif.isUp() || nif.isLoopback()) {
                    continue;
                }
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (a.getAddress().length == 4 && !a.isLoopbackAddress()) {
                        return a.getHostAddress();
                    }
                }
            }
        } catch (IOException e) {
            // fall through
        }
        return "127.0.0.1";
    }
}
