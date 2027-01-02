package tw.colin.shengjing.cast;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MalformedURLException;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Asks the Wi-Fi who can play music, and reads the description of everyone who answers. */
public final class Ssdp {
    public interface Found {
        /** On a thread of the search's own. The same device may turn up more than once. */
        void onFound(Renderer r);
    }

    private static final String[] WHAT = {"urn:schemas-upnp-org:device:MediaRenderer:1", "urn:schemas-upnp-org:service:AVTransport:1"};
    private static final int[] ASK_AT_MS = {0, 600, 1800};
    private static final int MAX_DEVICES = 48;

    private volatile boolean stop;
    private volatile DatagramSocket socket;

    public static InetSocketAddress everyone() throws IOException {
        return new InetSocketAddress(InetAddress.getByAddress(new byte[]{(byte) 239, (byte) 255, (byte) 255, (byte) 250}), 1900);
    }

    public void stop() {
        stop = true;
        DatagramSocket s = socket;
        if (s != null) s.close();
    }

    /** Takes about ms; what was found comes in the meantime. */
    public void search(final Route route, InetSocketAddress whom, int ms, final Found cb) throws IOException {
        ExecutorService readers = Executors.newFixedThreadPool(4);
        DatagramSocket s = route.udp();
        socket = s;
        try {
            Set<String> seen = new HashSet<String>();
            long t0 = System.nanoTime();
            int asked = 0;
            byte[] buf = new byte[8192];
            while (!stop) {
                int now = (int) ((System.nanoTime() - t0) / 1000000L);
                if (now >= ms) break;
                if (asked < ASK_AT_MS.length && now >= ASK_AT_MS[asked]) {
                    asked++;
                    for (String st : WHAT) {
                        byte[] q = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: " + st
                                + "\r\nUSER-AGENT: Florics UPnP/1.1\r\n\r\n").getBytes(LanHttp.UTF8);
                        s.send(new DatagramPacket(q, q.length, whom));
                    }
                }
                int next = asked < ASK_AT_MS.length ? Math.min(ms, ASK_AT_MS[asked]) : ms;
                s.setSoTimeout(Math.max(1, next - now));
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try {
                    s.receive(p);
                } catch (SocketTimeoutException e) {
                    continue;
                } catch (java.net.PortUnreachableException e) {
                    continue;
                }
                final URL u = location(new String(buf, 0, p.getLength(), LanHttp.UTF8), p.getAddress());
                if (u == null || seen.size() >= MAX_DEVICES || !seen.add(u.toString())) continue;
                readers.execute(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            Renderer r = Renderer.load(route, u, 2500, 4000);
                            if (!stop) cb.onFound(r);
                        } catch (IOException | RuntimeException ignored) {          // not a player, or not one we understand
                        }
                    }
                });
            }
        } catch (IOException e) {
            if (!stop) throw e;
        } finally {
            s.close();
            readers.shutdown();
            try {
                if (!stop) readers.awaitTermination(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                stop = true;
            }
        }
    }

    /** Where the description is, or null if this isn't a proper answer. It has to be on the device that answered. */
    static URL location(String answer, InetAddress from) {
        String[] lines = answer.split("\r?\n");
        if (!lines[0].matches("HTTP/1\\.\\d 200.*")) return null;
        for (String l : lines) {
            if (!l.regionMatches(true, 0, "LOCATION:", 0, 9)) continue;
            String v = l.substring(9).trim();
            if (v.length() > 500 || v.indexOf(' ') >= 0) return null;
            try {
                URL u = new URL(v);
                InetAddress a = LanHttp.literal(u.getHost());
                return "http".equals(u.getProtocol()) && u.getUserInfo() == null && a != null && a.equals(from) ? u : null;
            } catch (MalformedURLException e) {
                return null;
            }
        }
        return null;
    }
}
