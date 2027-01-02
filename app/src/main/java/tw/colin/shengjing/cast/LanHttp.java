package tw.colin.shengjing.cast;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.Charset;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * One plain http request to a device on the Wi-Fi, over a socket of our own. That way the app's ban on unencrypted
 * connections can stay on for everything else: it is about Android's HTTP classes, and there is no way to lift it for
 * "addresses on this Wi-Fi" only. No redirects, and there are limits on how long and how much a device may answer.
 */
final class LanHttp {
    static final Charset UTF8 = Charset.forName("UTF-8");
    private static final int MAX_HEAD = 16 * 1024;

    static final class Reply {
        final int code;
        final byte[] body;

        Reply(int code, byte[] body) {
            this.code = code;
            this.body = body;
        }
    }

    private LanHttp() {}

    static Reply get(Route r, URL u, int max, int connectMs, int readMs) throws IOException {
        return send(r, "GET", u, "", null, max, connectMs, readMs);
    }

    /** headers: complete lines. readMs is for the whole answer, not for each piece of it. */
    static Reply send(Route r, String method, URL u, String headers, byte[] body, int max, int connectMs, int readMs) throws IOException {
        InetAddress host = literal(u.getHost());
        if (host == null || !"http".equals(u.getProtocol())) throw new IOException("not a device's address");
        int port = u.getPort() < 0 ? 80 : u.getPort();
        Socket s = r.socket();
        try {
            s.connect(new InetSocketAddress(host, port), connectMs);
            s.setTcpNoDelay(true);
            long until = System.nanoTime() + readMs * 1000000L;
            String file = u.getFile().isEmpty() ? "/" : u.getFile();
            byte[] head = (method + " " + file + " HTTP/1.1\r\nHost: " + u.getHost() + ":" + port + "\r\nConnection: close\r\n"
                    + "User-Agent: Florics UPnP/1.0 DLNADOC/1.50\r\n" + headers
                    + (body == null ? "" : "Content-Length: " + body.length + "\r\n") + "\r\n").getBytes(UTF8);
            byte[] all = new byte[head.length + (body == null ? 0 : body.length)];
            System.arraycopy(head, 0, all, 0, head.length);
            if (body != null) System.arraycopy(body, 0, all, head.length, body.length);
            s.getOutputStream().write(all);              // in one piece: some devices only read once
            s.getOutputStream().flush();
            return read(new Timed(s, until), max);
        } finally {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    /** Only addresses in numbers: looking a name up would already tell someone something. */
    static InetAddress literal(String host) {
        String[] q = host == null ? new String[0] : host.split("\\.", -1);
        if (q.length != 4) return null;
        byte[] a = new byte[4];
        for (int i = 0; i < 4; i++) {
            if (!q[i].matches("\\d{1,3}") || Integer.parseInt(q[i]) > 255) return null;
            a[i] = (byte) Integer.parseInt(q[i]);
        }
        try {
            return InetAddress.getByAddress(a);
        } catch (IOException e) {
            return null;
        }
    }

    private static Reply read(Timed in, int max) throws IOException {
        for (int guard = 0; guard < 4; guard++) {
            String status = in.line(MAX_HEAD);
            String[] p = status.split(" ");
            if (!status.startsWith("HTTP/1.") || p.length < 2 || !p[1].matches("\\d{3}")) throw new IOException("not an HTTP answer");
            int code = Integer.parseInt(p[1]), left = MAX_HEAD;
            Map<String, String> h = new HashMap<String, String>();
            for (String l = in.line(left); !l.isEmpty(); l = in.line(left)) {
                left -= l.length() + 2;
                if (left <= 0) throw new IOException("headers too long");
                int c = l.indexOf(':');
                if (c > 0) h.put(l.substring(0, c).trim().toLowerCase(Locale.ROOT), l.substring(c + 1).trim());
            }
            if (code >= 100 && code < 200) continue;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            String len = h.get("content-length"), te = h.get("transfer-encoding");
            if (te != null && te.toLowerCase(Locale.ROOT).contains("chunked")) {
                while (true) {
                    String size = in.line(200).split(";")[0].trim();
                    if (!size.matches("[0-9a-fA-F]{1,7}")) throw new IOException("bad chunk");
                    int n = Integer.parseInt(size, 16);
                    if (n == 0) break;
                    in.copy(out, n, max, true);
                    in.line(200);
                }
            } else if (len != null) {
                if (!len.matches("\\d{1,9}")) throw new IOException("bad length");
                in.copy(out, Integer.parseInt(len), max, true);
            } else in.copy(out, Integer.MAX_VALUE, max, false);
            return new Reply(code, out.toByteArray());
        }
        throw new IOException("no final answer");
    }

    /** Reads until a moment, however slowly the device drips. */
    private static final class Timed {
        private final Socket s;
        private final InputStream in;
        private final long until;
        private final byte[] buf = new byte[8192];
        private int at, end;

        Timed(Socket s, long until) throws IOException {
            this.s = s;
            this.in = s.getInputStream();
            this.until = until;
        }

        private boolean fill() throws IOException {
            if (at < end) return true;
            long ms = (until - System.nanoTime()) / 1000000L;
            if (ms <= 0) throw new SocketTimeoutException("answer took too long");
            s.setSoTimeout((int) ms);
            at = 0;
            end = Math.max(0, in.read(buf));
            return end > 0;
        }

        String line(int max) throws IOException {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            while (true) {
                if (!fill()) throw new IOException("answer ends early");
                int c = buf[at++];
                if (c == '\n') break;
                if (b.size() >= max) throw new IOException("line too long");
                b.write(c);
            }
            String l = new String(b.toByteArray(), UTF8);
            return l.endsWith("\r") ? l.substring(0, l.length() - 1) : l;
        }

        void copy(ByteArrayOutputStream out, int n, int max, boolean exact) throws IOException {
            while (n > 0) {
                if (!fill()) {
                    if (exact) throw new IOException("answer ends early");
                    return;
                }
                int k = Math.min(n, end - at);
                if (out.size() + k > max) throw new IOException("answer too long");
                out.write(buf, at, k);
                at += k;
                n -= k;
            }
        }
    }
}
