package tw.colin.shengjing.cast;

import java.io.Closeable;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.List;

/** Makes a {@link Receiver} known: answers those who search for players, and says hello and goodbye by itself. */
final class Announcer implements Closeable {
    private static final int PORT = 1900, MAX_AGE = 1800, HELLO_MS = 300000;

    private final InetAddress address;
    private final String id, location;
    private final MulticastSocket in;
    private final DatagramSocket out;
    private volatile boolean closed;

    /** wildcard: where a socket bound to one address gets no multicast (everywhere but Windows). */
    Announcer(Route route, String id, String location, boolean wildcard) throws IOException {
        address = route.address();
        this.id = id;
        this.location = location;
        in = new MulticastSocket(null);
        DatagramSocket o = null;
        try {
            in.setReuseAddress(true);                       // Windows itself listens there too
            in.bind(wildcard ? new InetSocketAddress(PORT) : new InetSocketAddress(address, PORT));
            NetworkInterface ni = NetworkInterface.getByInetAddress(address);
            in.joinGroup(new InetSocketAddress(Ssdp.everyone().getAddress(), 0), ni);
            out = o = route.udp();
        } catch (IOException | RuntimeException e) {
            in.close();
            if (o != null) o.close();
            throw e instanceof IOException ? (IOException) e : new IOException(e);
        }
        thread("cast-answers", new Runnable() {
            @Override
            public void run() {
                listen();
            }
        });
        thread("cast-hello", new Runnable() {
            @Override
            public void run() {
                hello();
            }
        });
    }

    private static void thread(String name, Runnable r) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        t.start();
    }

    private String[] kinds() {
        return new String[]{"upnp:rootdevice", id, Receiver.DEVICE, Receiver.AVT, Receiver.RC, Receiver.CM};
    }

    private String usn(String kind) {
        return kind.equals(id) ? id : id + "::" + kind;
    }

    /** What to answer to a search; nothing if it isn't one, or is for something else. */
    List<String> answers(String q) {
        List<String> l = new ArrayList<String>();
        if (!q.startsWith("M-SEARCH * HTTP/1.")) return l;
        String st = "";
        boolean discover = false;
        for (String h : q.split("\r?\n")) {
            if (h.regionMatches(true, 0, "ST:", 0, 3)) st = h.substring(3).trim();
            else if (h.regionMatches(true, 0, "MAN:", 0, 4)) discover = h.contains("ssdp:discover");
        }
        if (!discover) return l;
        for (String k : kinds()) if (st.equals("ssdp:all") || st.equals(k))
            l.add("HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=" + MAX_AGE + "\r\nEXT:\r\nLOCATION: " + location + "\r\nSERVER: " + Receiver.SERVER
                    + "\r\nST: " + k + "\r\nUSN: " + usn(k) + "\r\n\r\n");
        return l;
    }

    private void listen() {
        byte[] b = new byte[2048];
        while (!closed) {
            try {
                DatagramPacket p = new DatagramPacket(b, b.length);
                in.receive(p);
                if (!Receiver.near(p.getAddress(), address)) continue;
                for (String a : answers(new String(b, 0, p.getLength(), LanHttp.UTF8))) send(a, new InetSocketAddress(p.getAddress(), p.getPort()));
            } catch (IOException e) {
                if (!closed) nap(200);
            }
        }
    }

    private void send(String s, InetSocketAddress to) throws IOException {
        byte[] b = s.getBytes(LanHttp.UTF8);
        out.send(new DatagramPacket(b, b.length, to));
    }

    private void tell(String what) {
        try {
            for (String k : kinds())
                send("NOTIFY * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\n" + (what.equals("ssdp:alive")
                        ? "CACHE-CONTROL: max-age=" + MAX_AGE + "\r\nLOCATION: " + location + "\r\nSERVER: " + Receiver.SERVER + "\r\n" : "")
                        + "NT: " + k + "\r\nNTS: " + what + "\r\nUSN: " + usn(k) + "\r\n\r\n", Ssdp.everyone());
        } catch (IOException ignored) {
        }
    }

    private synchronized void nap(long ms) {
        try {
            if (!closed) wait(ms);
        } catch (InterruptedException ignored) {
        }
    }

    private void hello() {
        while (!closed) {
            tell("ssdp:alive");
            nap(HELLO_MS);
        }
    }

    @Override
    public void close() {
        synchronized (this) {
            if (closed) return;
            closed = true;
            notifyAll();
        }
        tell("ssdp:byebye");
        in.close();
        out.close();
    }
}
