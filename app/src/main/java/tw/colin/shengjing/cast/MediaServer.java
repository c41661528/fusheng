package tw.colin.shengjing.cast;

import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Hands the song being cast, and its cover, to the device. It listens on the phone's Wi-Fi address only, and knows
 * nothing but what was put in by {@link #add}, each under a path of 128 random bits: there is no way from a request to
 * a file's name.
 */
public final class MediaServer implements Closeable {
    public interface Content {
        long length() throws IOException;

        /** Writes exactly count bytes from there on. */
        void send(OutputStream out, long from, long count) throws IOException;
    }

    private static final class Item {
        Content content;
        String mime, features, mode;
        volatile int requests;
        volatile boolean finished;
    }

    private static final int MAX_CONNECTIONS = 12, MAX_HEAD = 16 * 1024, HEAD_MS = 10000;
    private static final Pattern RANGE = Pattern.compile("bytes\\s*=\\s*(\\d{0,18})\\s*-\\s*(\\d{0,18})");

    private final ServerSocket server;
    private final Map<String, Item> items = new HashMap<String, Item>();
    private final Map<Socket, Item> open = new HashMap<Socket, Item>();
    private final SecureRandom random = new SecureRandom();
    private volatile boolean closed;

    MediaServer(InetAddress address) throws IOException {
        server = new ServerSocket();
        server.bind(new InetSocketAddress(address, 0), 16);
        thread("cast-server", new Runnable() {
            @Override
            public void run() {
                accept();
            }
        });
    }

    private static void thread(String name, Runnable r) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        t.start();
    }

    /** The address where the device finds it. features: the DLNA line about it. */
    String add(Content c, String mime, String features, String ext, boolean audio) {
        byte[] b = new byte[16];
        random.nextBytes(b);
        StringBuilder p = new StringBuilder("/");
        for (byte x : b) p.append(String.format(Locale.US, "%02x", x));
        p.append('.').append(ext);
        Item i = new Item();
        i.content = c;
        i.mime = mime;
        i.features = features;
        i.mode = audio ? "Streaming" : "Interactive";
        synchronized (items) {
            items.put(p.toString(), i);
        }
        return "http://" + server.getInetAddress().getHostAddress() + ":" + server.getLocalPort() + p;
    }

    /** Forgets everything else, and cuts off whoever is still reading that. Nulls don't count. */
    void only(String... urls) {
        Set<Socket> cut = new HashSet<Socket>();
        synchronized (items) {
            Set<Item> keep = new HashSet<Item>();
            for (String u : urls) if (u != null) keep.add(items.get(u.substring(u.lastIndexOf('/'))));
            items.values().retainAll(keep);
            for (Map.Entry<Socket, Item> e : open.entrySet()) if (e.getValue() != null && !keep.contains(e.getValue())) cut.add(e.getKey());
            if (urls.length == 0) cut.addAll(open.keySet());
        }
        for (Socket s : cut) quiet(s);
    }

    private Item item(String url) {
        synchronized (items) {
            return items.get(url.substring(url.lastIndexOf('/')));
        }
    }

    /** Whether the device ever came for it. */
    boolean asked(String url) {
        Item i = item(url);
        return i != null && i.requests > 0;
    }

    /** Whether the last byte of it was sent. */
    boolean finished(String url) {
        Item i = item(url);
        return i != null && i.finished;
    }

    @Override
    public void close() {
        closed = true;
        try {
            server.close();
        } catch (IOException ignored) {
        }
        only();
    }

    private static void quiet(Socket s) {
        try {
            s.close();
        } catch (IOException ignored) {
        }
    }

    private void accept() {
        while (!closed) {
            final Socket s;
            try {
                s = server.accept();
            } catch (IOException e) {
                if (closed) return;
                try {
                    Thread.sleep(100);
                } catch (InterruptedException i) {
                    return;
                }
                continue;
            }
            synchronized (items) {
                if (closed || open.size() >= MAX_CONNECTIONS) {
                    quiet(s);
                    continue;
                }
                open.put(s, null);
            }
            thread("cast-send", new Runnable() {
                @Override
                public void run() {
                    try {
                        answer(s);
                    } catch (IOException | RuntimeException ignored) {          // the device hung up: they do that all the time
                    } finally {
                        synchronized (items) {
                            open.remove(s);
                        }
                        quiet(s);
                    }
                }
            });
        }
    }

    private void answer(Socket s) throws IOException {
        s.setTcpNoDelay(true);
        String[] lines = head(s);
        String[] q = lines[0].split(" ");
        OutputStream out = s.getOutputStream();
        boolean get = q[0].equals("GET");
        if (q.length != 3 || !q[2].startsWith("HTTP/1.")) {
            reply(out, "400 Bad Request", "", 0);
            return;
        }
        if (!get && !q[0].equals("HEAD")) {
            reply(out, "405 Method Not Allowed", "Allow: GET, HEAD\r\n", 0);
            return;
        }
        String path = q[1];
        if (path.startsWith("http://")) path = path.indexOf('/', 7) < 0 ? "/" : path.substring(path.indexOf('/', 7));
        Item i;
        synchronized (items) {
            i = items.get(path);
            if (i != null) open.put(s, i);
        }
        if (i == null) {
            reply(out, "404 Not Found", "", 0);
            return;
        }
        long total = i.content.length(), from = 0, to = total - 1;
        boolean part = false;
        for (String l : lines) {
            if (!l.regionMatches(true, 0, "Range:", 0, 6)) continue;
            Matcher m = RANGE.matcher(l.substring(6).trim());
            if (!m.matches() || m.group(1).isEmpty() && m.group(2).isEmpty()) continue;     // one we don't know: the whole file is a valid answer
            long a = m.group(1).isEmpty() ? Math.max(0, total - Long.parseLong(m.group(2))) : Long.parseLong(m.group(1));
            long b = m.group(1).isEmpty() || m.group(2).isEmpty() ? total - 1 : Math.min(total - 1, Long.parseLong(m.group(2)));
            if (!m.group(1).isEmpty() && !m.group(2).isEmpty() && Long.parseLong(m.group(2)) < a) continue;
            if (a >= total) {
                reply(out, "416 Range Not Satisfiable", "Content-Range: bytes */" + total + "\r\n", 0);
                return;
            }
            from = a;
            to = b;
            part = true;
        }
        long n = to - from + 1;
        i.requests++;
        reply(out, part ? "206 Partial Content" : "200 OK", "Content-Type: " + i.mime + "\r\nAccept-Ranges: bytes\r\n"
                + (part ? "Content-Range: bytes " + from + "-" + to + "/" + total + "\r\n" : "")
                + "transferMode.dlna.org: " + i.mode + "\r\ncontentFeatures.dlna.org: " + i.features + "\r\n", n);
        if (!get || n <= 0) return;
        i.content.send(out, from, n);
        out.flush();
        if (to == total - 1) i.finished = true;
        // let the last bytes arrive before the connection goes
        s.shutdownOutput();
        s.setSoTimeout(5000);
        InputStream in = s.getInputStream();
        byte[] rest = new byte[512];
        for (int k = 0; k < 8 && in.read(rest) >= 0; k++) ;
    }

    /** The request's lines; the whole of it has to arrive in time. */
    private static String[] head(Socket s) throws IOException {
        long until = System.nanoTime() + HEAD_MS * 1000000L;
        InputStream in = new BufferedInputStream(s.getInputStream(), 2048);
        StringBuilder b = new StringBuilder();
        while (b.length() < MAX_HEAD) {
            if (in.available() == 0) {
                long ms = (until - System.nanoTime()) / 1000000L;
                if (ms <= 0) throw new IOException("slow request");
                s.setSoTimeout((int) ms);
            }
            int c = in.read();
            if (c < 0) throw new IOException("request ends early");
            if (c != '\r') b.append((char) c);
            int n = b.length();
            if (n >= 2 && b.charAt(n - 1) == '\n' && b.charAt(n - 2) == '\n') return b.toString().split("\n");
        }
        throw new IOException("request too long");
    }

    private static void reply(OutputStream out, String status, String headers, long length) throws IOException {
        out.write(("HTTP/1.1 " + status + "\r\nServer: Florics UPnP/1.0 DLNADOC/1.50\r\n" + headers + "Content-Length: " + length
                + "\r\nConnection: close\r\n\r\n").getBytes(LanHttp.UTF8));
        out.flush();
    }
}
