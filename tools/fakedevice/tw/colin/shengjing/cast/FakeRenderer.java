package tw.colin.shengjing.cast;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A pretend DLNA device for the tests, on this computer only (127.0.0.1): it answers searches, describes itself, takes
 * commands, really fetches the song, and "plays" it by letting time pass. What is different from one real device to
 * the next can be switched on and off.
 */
public final class FakeRenderer implements Route {
    static final Charset UTF8 = Charset.forName("UTF-8");

    public volatile String sink = "http-get:*:audio/flac:*,http-get:*:audio/mpeg:DLNA.ORG_PN=MP3,http-get:*:audio/wav:*";
    /** Types it says no to although they are in its list, and types it takes but then fails on. */
    public volatile String refuses = "", chokesOn = "";
    public volatile boolean knowsPosition = true, canSeek = true, canPause = true, fetches = true, seekOnlyWhilePlaying = true;
    public volatile boolean startsAfterSeek;
    public volatile int busyMs = 60;
    public volatile long lengthMs = -1;         // -1: what it is told
    public volatile int volume = 20;
    public final List<String> log = Collections.synchronizedList(new ArrayList<String>());
    public volatile byte[] fetched = new byte[0];
    public volatile String fetchedType = "", meta = "", uri = "", features = "";

    private final HttpServer http;
    private final DatagramSocket udp;
    private volatile String state = "NO_MEDIA_PRESENT";
    private volatile boolean error;
    private volatile long base, since, length;
    private volatile int round;

    public FakeRenderer() throws IOException {
        http = HttpServer.create(new InetSocketAddress(address(), 0), 0);
        http.setExecutor(Executors.newCachedThreadPool());
        http.createContext("/", new HttpHandler() {
            @Override
            public void handle(HttpExchange x) throws IOException {
                try {
                    answer(x);
                } finally {
                    x.close();
                }
            }
        });
        http.start();
        udp = new DatagramSocket(0, address());
        Thread t = new Thread("fake-ssdp") {
            @Override
            public void run() {
                listen();
            }
        };
        t.setDaemon(true);
        t.start();
    }

    // ------------------------------------------------------------------ the way to it

    @Override
    public InetAddress address() {
        try {
            return InetAddress.getByAddress(new byte[]{127, 0, 0, 1});
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public Socket socket() {
        return new Socket();
    }

    @Override
    public DatagramSocket udp() throws IOException {
        return new DatagramSocket(0, address());
    }

    public InetSocketAddress search() {
        return new InetSocketAddress(address(), udp.getLocalPort());
    }

    public URL description() throws IOException {
        return new URL("http://127.0.0.1:" + http.getAddress().getPort() + "/dev/desc.xml");
    }

    /** To be typed in. */
    public String typed() {
        return "127.0.0.1:" + http.getAddress().getPort();
    }

    public Renderer renderer() throws IOException {
        return Renderer.load(this, description(), 1000, 1000);
    }

    /** Gone, as if the plug was pulled. */
    public void die() {
        round++;
        http.stop(0);
        udp.close();
    }

    // ------------------------------------------------------------------ someone with the device's own remote control

    public synchronized void userPause() {
        hold();
        state = "PAUSED_PLAYBACK";
    }

    public synchronized void userPlay() {
        since = now();
        state = "PLAYING";
    }

    public synchronized void userStop() {
        hold();
        base = 0;
        state = "STOPPED";
    }

    public synchronized void userPlaysElsewhere() {
        uri = "http://192.0.2.7/other.mp3";
        base = 0;
        since = now();
        length = 1000000;
        state = "PLAYING";
    }

    public synchronized String state() {
        if (state.equals("PLAYING") && length > 0 && place() >= length) {
            base = 0;
            state = "STOPPED";
        }
        return state;
    }

    public synchronized long place() {
        return state.equals("PLAYING") ? base + now() - since : base;
    }

    public int count(String what) {
        int n = 0;
        synchronized (log) {
            for (String l : log) if (l.startsWith(what)) n++;
        }
        return n;
    }

    // ------------------------------------------------------------------ inside

    private static long now() {
        return System.nanoTime() / 1000000L;
    }

    private void hold() {
        base = place();
    }

    private void listen() {
        byte[] b = new byte[2048];
        while (!udp.isClosed()) {
            try {
                DatagramPacket p = new DatagramPacket(b, b.length);
                udp.receive(p);
                String q = new String(b, 0, p.getLength(), UTF8);
                if (!q.startsWith("M-SEARCH * HTTP/1.1\r\n") || !q.contains("MAN: \"ssdp:discover\"")) continue;
                log.add("search");
                String[] out = {
                        "garbage \u0000\u0001", "HTTP/1.1 200 OK\r\nST: x\r\n\r\n",                  // nonsense from others
                        "HTTP/1.1 200 OK\r\nLOCATION: http://192.0.2.9:80/evil.xml\r\n\r\n",        // not where it came from
                        "HTTP/1.1 200 OK\r\nLOCATION: file:///etc/passwd\r\n\r\n",
                        "HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1800\r\nLocation: " + description() + "\r\nST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n"};
                for (String o : out) {
                    byte[] a = o.getBytes(UTF8);
                    udp.send(new DatagramPacket(a, a.length, p.getSocketAddress()));
                }
            } catch (IOException ignored) {
            }
        }
    }

    private static void send(HttpExchange x, int code, String body) throws IOException {
        byte[] b = body.getBytes(UTF8);
        x.getResponseHeaders().add("Content-Type", "text/xml; charset=\"utf-8\"");
        x.sendResponseHeaders(code, b.length);
        x.getResponseBody().write(b);
    }

    private void answer(HttpExchange x) throws IOException {
        String path = x.getRequestURI().getPath();
        if (path.equals("/dev/desc.xml") || path.equals("/device.xml")) {
            send(x, 200, "<?xml version=\"1.0\"?><root xmlns=\"urn:schemas-upnp-org:device-1-0\"><device><deviceType>urn:x:device:Box:1</deviceType>"
                    + "<friendlyName>Box</friendlyName><UDN>uuid:box</UDN><deviceList><device><friendlyName>客廳 &amp; 電視</friendlyName><modelName>Fake TV</modelName>"
                    + "<UDN>uuid:fake</UDN><serviceList>" + service("AVTransport", "ctl/avt") + service("RenderingControl", "/rc") + service("ConnectionManager", "/cm")
                    + "</serviceList></device></deviceList></device></root>");
        } else if (path.equals("/scpd/RenderingControl")) {
            send(x, 200, "<scpd xmlns=\"urn:schemas-upnp-org:service-1-0\"><serviceStateTable><stateVariable><name>Volume</name><allowedValueRange><minimum>0</minimum>"
                    + "<maximum>50</maximum></allowedValueRange></stateVariable></serviceStateTable></scpd>");
        } else if (x.getRequestMethod().equals("POST")) {
            String action = x.getRequestHeaders().getFirst("SOAPACTION"), body = new String(all(x.getRequestBody()), UTF8);
            action = action.substring(action.indexOf('#') + 1).replace("\"", "");
            int fault = 0;
            String out = "";
            try {
                out = act(action, body);
            } catch (NumberFormatException e) {
                fault = Integer.parseInt(e.getMessage());
            }
            String env = "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body>";
            if (fault != 0) send(x, 500, env + "<s:Fault><detail><UPnPError><errorCode>" + fault + "</errorCode></UPnPError></detail></s:Fault></s:Body></s:Envelope>");
            else send(x, 200, env + "<u:" + action + "Response xmlns:u=\"x\">" + out + "</u:" + action + "Response></s:Body></s:Envelope>");
        } else send(x, 404, "");
    }

    private static String service(String kind, String url) {
        return "<service><serviceType>urn:schemas-upnp-org:service:" + kind + ":1</serviceType><controlURL>" + url + "</controlURL><SCPDURL>/scpd/" + kind + "</SCPDURL></service>";
    }

    static byte[] all(InputStream in) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[16384];
        for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
        return o.toByteArray();
    }

    private static String arg(String body, String name) {
        Matcher m = Pattern.compile("<" + name + ">(.*?)</" + name + ">", Pattern.DOTALL).matcher(body);
        return m.find() ? m.group(1).replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&") : "";
    }

    /** Throws the number of a UPnP error. */
    private synchronized String act(String action, String body) {
        String st = state();
        switch (action) {
            case "GetProtocolInfo": return "<Source></Source><Sink>" + sink + "</Sink>";
            case "GetVolume": return "<CurrentVolume>" + volume + "</CurrentVolume>";
            case "SetVolume":
                volume = Integer.parseInt(arg(body, "DesiredVolume"));
                log.add("volume " + volume);
                return "";
            case "GetTransportInfo":
                return "<CurrentTransportState>" + st + "</CurrentTransportState><CurrentTransportStatus>" + (error ? "ERROR_OCCURRED" : "OK")
                        + "</CurrentTransportStatus><CurrentSpeed>1</CurrentSpeed>";
            case "GetPositionInfo":
                return "<Track>1</Track><TrackDuration>" + Control.time(length) + "</TrackDuration><TrackURI>" + uri + "</TrackURI><RelTime>"
                        + (knowsPosition ? Control.time(place()) : "NOT_IMPLEMENTED") + "</RelTime>";
            case "SetAVTransportURI":
                meta = arg(body, "CurrentURIMetaData");
                Matcher type = Pattern.compile("protocolInfo=\"http-get:\\*:([^:]*):").matcher(meta);
                String t = type.find() ? type.group(1) : "?";
                log.add("uri " + t);
                if (refuses.contains(t)) throw new NumberFormatException("714");
                uri = arg(body, "CurrentURI");
                base = 0;
                round++;
                error = false;
                state = "STOPPED";
                Matcher d = Pattern.compile(" duration=\"(\\d+:\\d+:\\d+)").matcher(meta);
                length = lengthMs >= 0 ? lengthMs : d.find() ? Control.parseTime(d.group(1)) : 0;
                return "";
            case "Play":
                log.add("play");
                if (st.equals("PAUSED_PLAYBACK")) userPlay();
                else if (!st.equals("PLAYING")) {
                    state = "TRANSITIONING";
                    begin(++round, uri);
                }
                return "";
            case "Pause":
                if (!canPause) throw new NumberFormatException("401");
                log.add("pause");
                if (!st.equals("PLAYING")) throw new NumberFormatException("701");
                userPause();
                return "";
            case "Stop":
                log.add("stop");
                round++;
                userStop();
                return "";
            case "Seek":
                log.add("seek " + arg(body, "Target"));
                if (!canSeek) throw new NumberFormatException("710");
                if (seekOnlyWhilePlaying && !st.equals("PLAYING") && !st.equals("PAUSED_PLAYBACK")) throw new NumberFormatException("701");
                base = Control.parseTime(arg(body, "Target"));
                since = now();
                if (startsAfterSeek) state = "PLAYING";
                return "";
            default: throw new NumberFormatException("401");
        }
    }

    private void begin(final int r, final String u) {
        new Thread("fake-play") {
            @Override
            public void run() {
                boolean ok = false;
                try {
                    Thread.sleep(busyMs);
                    if (fetches) {
                        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
                        c.setReadTimeout(5000);
                        fetchedType = c.getContentType();
                        features = String.valueOf(c.getHeaderField("contentFeatures.dlna.org"));
                        fetched = all(c.getInputStream());
                        ok = !chokesOn.contains(String.valueOf(fetchedType));
                    } else Thread.sleep(600000);
                } catch (IOException | InterruptedException ignored) {
                }
                synchronized (FakeRenderer.this) {
                    if (r != round) return;
                    error = !ok;
                    if (ok) userPlay();
                    else state = "STOPPED";
                }
            }
        }.start();
    }
}
