package tw.colin.shengjing.cast;

import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.util.Locale;

/**
 * Brings a song that another device offers into a file of our own, and lets it be read while it is still coming. No
 * redirects, no names to look up, and a limit on the size. A connection that breaks is taken up again where it broke.
 */
public final class Fetch implements MediaServer.Content, Closeable {
    private static final int TRIES = 6, CONNECT_MS = 4000, READ_MS = 10000, LENGTH_MS = 20000;
    /** Without a length it can't be told how much is coming, so less is taken. */
    private static final long MAX_UNKNOWN = 512L << 20;

    private final Route route;
    private final URL url;
    private final File file;
    private final long max;
    private final Object lock = new Object();
    private long have, length = -1;
    private boolean done, failed, closed;
    private Socket socket;
    private MediaServer local;
    private String localUrl;

    public Fetch(Route route, URL url, File file, long max) {
        this.route = route;
        this.url = url;
        this.file = file;
        this.max = max;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                work();
            }
        }, "cast-fetch");
        t.setDaemon(true);
        t.start();
    }

    /** An address on this computer only, for a decoder that wants one. */
    public synchronized String local() throws IOException {
        if (localUrl == null) {
            local = new MediaServer(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}));
            localUrl = local.add(this, "application/octet-stream", "DLNA.ORG_OP=01", "bin", true);
        }
        return localUrl;
    }

    /** Waits until it is known; throws if there is nothing to be had. */
    @Override
    public long length() throws IOException {
        long until = System.nanoTime() + LENGTH_MS * 1000000L;
        synchronized (lock) {
            while (length < 0) {
                long ms = (until - System.nanoTime()) / 1000000L;
                if (failed || closed || ms <= 0) throw new IOException("the song didn't come");
                pause(ms);
            }
            return length;
        }
    }

    public boolean failed() {
        synchronized (lock) {
            return failed;
        }
    }

    public boolean complete() {
        synchronized (lock) {
            return done;
        }
    }

    /** Waits for the first of these bytes; gives back how many there were, -1 at the end. */
    public int read(long at, byte[] b, int off, int n) throws IOException {
        if (n <= 0) return 0;
        synchronized (lock) {
            while (have <= at) {
                if (done || length >= 0 && at >= length) return -1;
                if (failed || closed) throw new IOException("the rest didn't come");
                pause(1000);
            }
            n = (int) Math.min(n, have - at);
        }
        RandomAccessFile f = new RandomAccessFile(file, "r");
        try {
            f.seek(at);
            return f.read(b, off, n);
        } finally {
            f.close();
        }
    }

    @Override
    public void send(OutputStream out, long from, long count) throws IOException {
        byte[] b = new byte[64 * 1024];
        while (count > 0) {
            int n = read(from, b, 0, (int) Math.min(b.length, count));
            if (n < 0) throw new IOException("ends early");
            out.write(b, 0, n);
            from += n;
            count -= n;
        }
    }

    private void pause(long ms) throws IOException {
        try {
            lock.wait(ms);
        } catch (InterruptedException e) {
            throw new IOException("interrupted");
        }
    }

    /** Ends everything and deletes the file. */
    @Override
    public void close() {
        Socket s;
        synchronized (lock) {
            closed = true;
            s = socket;
            lock.notifyAll();
        }
        quiet(s);
        synchronized (this) {
            if (local != null) local.close();
        }
        file.delete();                          // or by the worker, if that still has it open
    }

    private static void quiet(Closeable c) {
        if (c != null) try {
            c.close();
        } catch (IOException ignored) {
        }
    }

    private void work() {
        int tries = 0;
        boolean ok = false;
        try {
            RandomAccessFile f = new RandomAccessFile(file, "rw");
            try {
                f.setLength(0);
                while (!ok && tries < TRIES) {
                    long before = have;
                    try {
                        ok = once(f);
                        if (!ok) break;
                    } catch (IOException e) {
                        synchronized (lock) {
                            if (closed) break;
                        }
                        tries = have > before ? 1 : tries + 1;
                        Thread.sleep(250L * tries);
                    }
                }
            } finally {
                f.close();
            }
        } catch (IOException | InterruptedException ignored) {
        }
        boolean gone;
        synchronized (lock) {
            done = ok;
            failed = !ok;
            gone = closed;
            lock.notifyAll();
        }
        if (gone) file.delete();
    }

    /** One connection. True: all there. False: there is no point in trying again. */
    private boolean once(RandomAccessFile f) throws IOException {
        InetAddress host = LanHttp.literal(url.getHost());
        if (host == null || !"http".equals(url.getProtocol())) return false;
        Socket s = route.socket();
        try {
            synchronized (lock) {
                if (closed) return false;
                socket = s;
            }
            int port = url.getPort() < 0 ? 80 : url.getPort();
            s.connect(new InetSocketAddress(host, port), CONNECT_MS);
            s.getOutputStream().write(("GET " + (url.getFile().isEmpty() ? "/" : url.getFile()) + " HTTP/1.1\r\nHost: " + url.getHost() + ":" + port
                    + "\r\nConnection: close\r\nUser-Agent: Florics UPnP/1.0 DLNADOC/1.50\r\ntransferMode.dlna.org: Streaming\r\n"
                    + (have > 0 ? "Range: bytes=" + have + "-\r\n" : "") + "\r\n").getBytes(LanHttp.UTF8));
            InputStream in = new BufferedInputStream(s.getInputStream(), 64 * 1024);
            String[] head = MediaServer.head(s, in);
            String[] p = head[0].split(" ");
            if (!head[0].startsWith("HTTP/1.") || p.length < 2) return false;
            boolean part = p[1].equals("206");
            if (p[1].startsWith("5")) throw new IOException("busy");
            if (!part && !p[1].equals("200")) return false;
            long len = -1, from = 0;
            boolean chunked = false;
            for (String l : head) {
                int c = l.indexOf(':');
                if (c < 0) continue;
                String k = l.substring(0, c).trim().toLowerCase(Locale.ROOT), v = l.substring(c + 1).trim();
                if (k.equals("content-length") && v.matches("\\d{1,15}")) len = Long.parseLong(v);
                else if (k.equals("transfer-encoding")) chunked |= v.toLowerCase(Locale.ROOT).contains("chunked");
                else if (k.equals("content-range") && v.matches("bytes \\d{1,15}-.*")) from = Long.parseLong(v.substring(6, v.indexOf('-')));
            }
            if (chunked) len = -1;
            if (from > have) return false;
            long total = len < 0 ? -1 : from + len, limit = total < 0 ? Math.min(max, MAX_UNKNOWN) : max;
            synchronized (lock) {
                if (total == 0 || total > limit || length >= 0 && total >= 0 && total != length) return false;
                if (total > 0 && length < 0) length = total;
                lock.notifyAll();
            }
            s.setSoTimeout(READ_MS);
            InputStream body = chunked ? new Chunks(in) : in;
            byte[] b = new byte[64 * 1024];
            long at = from;
            while (total < 0 || at < total) {
                int n = body.read(b, 0, total < 0 ? b.length : (int) Math.min(b.length, total - at));
                if (n < 0) break;
                if (at + n > limit) return false;
                int skip = (int) Math.min(n, Math.max(0, have - at));        // it began at the start again
                if (n > skip) {
                    f.seek(at + skip);
                    f.write(b, skip, n - skip);
                }
                at += n;
                synchronized (lock) {
                    if (closed) return false;
                    if (at > have) have = at;
                    lock.notifyAll();
                }
            }
            if (total >= 0 && at < total) throw new IOException("ends early");
            synchronized (lock) {
                if (length < 0) length = have;
                return have > 0 && have == length;
            }
        } finally {
            quiet(s);
        }
    }

    /** A body that comes in pieces, each with its length in front. */
    private static final class Chunks extends InputStream {
        private final InputStream in;
        private long left;
        private boolean first = true, end;

        Chunks(InputStream in) {
            this.in = in;
        }

        private String line() throws IOException {
            StringBuilder b = new StringBuilder();
            for (int c; (c = in.read()) != '\n'; ) {
                if (c < 0 || b.length() > 200) throw new IOException("bad chunk");
                if (c != '\r') b.append((char) c);
            }
            return b.toString();
        }

        @Override
        public int read() throws IOException {
            byte[] b = new byte[1];
            return read(b, 0, 1) < 0 ? -1 : b[0] & 0xFF;
        }

        @Override
        public int read(byte[] b, int off, int n) throws IOException {
            if (end) return -1;
            if (left == 0) {
                if (!first) line();
                first = false;
                String l = line().split(";", 2)[0].trim();
                if (!l.matches("[0-9a-fA-F]{1,8}")) throw new IOException("bad chunk");
                left = Long.parseLong(l, 16);
                if (left == 0) {
                    end = true;
                    return -1;
                }
            }
            int k = in.read(b, off, (int) Math.min(n, left));
            if (k < 0) throw new IOException("ends early");
            left -= k;
            return k;
        }
    }
}
