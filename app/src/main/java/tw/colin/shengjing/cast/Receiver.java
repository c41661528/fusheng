package tw.colin.shengjing.cast;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MalformedURLException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The other end of casting: a DLNA player that others on the same network can send songs to. It speaks the protocol; the
 * playing is up to the {@link Host}. Everything that comes in is from strangers: it listens on one address, only talks to
 * neighbours, only takes songs from neighbours, and everything has a limit.
 */
public final class Receiver implements Closeable {
    /** What plays. Called on threads of the receiver; nothing may take long. */
    public interface Host {
        /** Play this from the start, instead of whatever plays now. */
        void start(Item i);

        void play();

        void pause();

        void stop();

        void seek(long ms);

        /** 0 to 100. */
        int volume();

        void setVolume(int v);

        /** About the song last started. */
        Status status();
    }

    /** A song that someone sends. The texts are cleaned, but may be empty. */
    public static final class Item {
        public final URL url;
        public final String title, artist, album;
        /** Or null. */
        public final URL cover;
        /** 0: not said. */
        public final long durationMs;
        /** Sent by another Florics. */
        public final boolean florics;
        final String uri, meta;

        Item(URL url, String uri, String meta, boolean florics, String title, String artist, String album, URL cover, long durationMs) {
            this.url = url;
            this.uri = uri;
            this.meta = meta;
            this.florics = florics;
            this.title = title;
            this.artist = artist;
            this.album = album;
            this.cover = cover;
            this.durationMs = durationMs;
        }
    }

    public static final class Status {
        public static final int STOPPED = 0, LOADING = 1, PLAYING = 2, PAUSED = 3;
        final int state;
        final boolean error;
        final long ms, durationMs;

        public Status(int state, boolean error, long ms, long durationMs) {
            this.state = state;
            this.error = error;
            this.ms = ms;
            this.durationMs = durationMs;
        }
    }

    /** Always the same if it is free, so that an address is enough to find a device that no search reaches. */
    public static final int PORT = 38520;
    static final String DEVICE = "urn:schemas-upnp-org:device:MediaRenderer:1", AVT = "urn:schemas-upnp-org:service:AVTransport:1",
            RC = "urn:schemas-upnp-org:service:RenderingControl:1", CM = "urn:schemas-upnp-org:service:ConnectionManager:1",
            SERVER = "Florics/1.0 UPnP/1.0 DLNADOC/1.50";
    private static final String[] STATES = {"STOPPED", "TRANSITIONING", "PLAYING", "PAUSED_PLAYBACK"};
    private static final int MAX_CONNECTIONS = 24, MAX_BODY = 128 * 1024, BODY_MS = 5000, MAX_SUBSCRIBERS = 16, MAX_SECONDS = 1800;

    /** name | in or out argument : its state variable … */
    private static final String[] AVT_ACTIONS = {
            "SetAVTransportURI|>InstanceID:A_ARG_TYPE_InstanceID|>CurrentURI:AVTransportURI|>CurrentURIMetaData:AVTransportURIMetaData",
            "GetMediaInfo|>InstanceID:A_ARG_TYPE_InstanceID|<NrTracks:NumberOfTracks|<MediaDuration:CurrentMediaDuration|<CurrentURI:AVTransportURI"
                    + "|<CurrentURIMetaData:AVTransportURIMetaData|<NextURI:NextAVTransportURI|<NextURIMetaData:NextAVTransportURIMetaData"
                    + "|<PlayMedium:PlaybackStorageMedium|<RecordMedium:RecordStorageMedium|<WriteStatus:RecordMediumWriteStatus",
            "GetTransportInfo|>InstanceID:A_ARG_TYPE_InstanceID|<CurrentTransportState:TransportState|<CurrentTransportStatus:TransportStatus|<CurrentSpeed:TransportPlaySpeed",
            "GetPositionInfo|>InstanceID:A_ARG_TYPE_InstanceID|<Track:CurrentTrack|<TrackDuration:CurrentTrackDuration|<TrackMetaData:CurrentTrackMetaData"
                    + "|<TrackURI:CurrentTrackURI|<RelTime:RelativeTimePosition|<AbsTime:AbsoluteTimePosition|<RelCount:RelativeCounterPosition|<AbsCount:AbsoluteCounterPosition",
            "GetDeviceCapabilities|>InstanceID:A_ARG_TYPE_InstanceID|<PlayMedia:PossiblePlaybackStorageMedia|<RecMedia:PossibleRecordStorageMedia|<RecQualityModes:PossibleRecordQualityModes",
            "GetTransportSettings|>InstanceID:A_ARG_TYPE_InstanceID|<PlayMode:CurrentPlayMode|<RecQualityMode:CurrentRecordQualityMode",
            "GetCurrentTransportActions|>InstanceID:A_ARG_TYPE_InstanceID|<Actions:CurrentTransportActions",
            "Stop|>InstanceID:A_ARG_TYPE_InstanceID", "Play|>InstanceID:A_ARG_TYPE_InstanceID|>Speed:TransportPlaySpeed", "Pause|>InstanceID:A_ARG_TYPE_InstanceID",
            "Seek|>InstanceID:A_ARG_TYPE_InstanceID|>Unit:A_ARG_TYPE_SeekMode|>Target:A_ARG_TYPE_SeekTarget",
            "Next|>InstanceID:A_ARG_TYPE_InstanceID", "Previous|>InstanceID:A_ARG_TYPE_InstanceID"};
    private static final String[] RC_ACTIONS = {
            "ListPresets|>InstanceID:A_ARG_TYPE_InstanceID|<CurrentPresetNameList:PresetNameList",
            "SelectPreset|>InstanceID:A_ARG_TYPE_InstanceID|>PresetName:A_ARG_TYPE_PresetName",
            "GetVolume|>InstanceID:A_ARG_TYPE_InstanceID|>Channel:A_ARG_TYPE_Channel|<CurrentVolume:Volume",
            "SetVolume|>InstanceID:A_ARG_TYPE_InstanceID|>Channel:A_ARG_TYPE_Channel|>DesiredVolume:Volume",
            "GetMute|>InstanceID:A_ARG_TYPE_InstanceID|>Channel:A_ARG_TYPE_Channel|<CurrentMute:Mute",
            "SetMute|>InstanceID:A_ARG_TYPE_InstanceID|>Channel:A_ARG_TYPE_Channel|>DesiredMute:Mute"};
    private static final String[] CM_ACTIONS = {
            "GetProtocolInfo|<Source:SourceProtocolInfo|<Sink:SinkProtocolInfo", "GetCurrentConnectionIDs|<ConnectionIDs:CurrentConnectionIDs",
            "GetCurrentConnectionInfo|>ConnectionID:A_ARG_TYPE_ConnectionID|<RcsID:A_ARG_TYPE_RcsID|<AVTransportID:A_ARG_TYPE_AVTransportID"
                    + "|<ProtocolInfo:A_ARG_TYPE_ProtocolInfo|<PeerConnectionManager:A_ARG_TYPE_ConnectionManager|<PeerConnectionID:A_ARG_TYPE_ConnectionID"
                    + "|<Direction:A_ARG_TYPE_Direction|<Status:A_ARG_TYPE_ConnectionStatus"};

    private static final class Fault extends Exception {
        private static final long serialVersionUID = 1;
        final int code;

        Fault(int code) {
            super(String.valueOf(code), null, false, false);
            this.code = code;
        }
    }

    private static final class Subscriber {
        String service, sid;
        URL url;
        long until, seq;
        String told = "";
    }

    public final String id;
    private final Host host;
    private final Route route;
    private final String name, sink;
    private ServerSocket server;
    private final Announcer announcer;
    private final List<Socket> open = new ArrayList<Socket>();
    private final Map<String, Subscriber> subscribers = new LinkedHashMap<String, Subscriber>();
    private volatile boolean closed;
    // guarded by this
    private Item item;
    private boolean started;
    private int loud = -1;              // while muted: the volume before

    /**
     * id: "uuid:…", the same every time. mimes: what the host can play. announce: false for the tests that know where it is.
     * wildcard: see {@link Announcer}.
     */
    public Receiver(Route route, String id, String name, String[] mimes, Host host, boolean announce, boolean wildcard) throws IOException {
        this.route = route;
        this.id = id;
        this.name = name;
        this.host = host;
        StringBuilder b = new StringBuilder();
        for (String m : mimes) b.append(b.length() > 0 ? "," : "").append("http-get:*:").append(m).append(":*");
        sink = b.toString();
        server = new ServerSocket();
        try {
            try {
                server.bind(new InetSocketAddress(route.address(), PORT), 16);
            } catch (IOException e) {
                server.close();
                server = new ServerSocket();
                server.bind(new InetSocketAddress(route.address(), 0), 16);
            }
            announcer = announce ? new Announcer(route, id, location(), wildcard) : null;
        } catch (IOException e) {
            server.close();
            throw e;
        }
        thread("cast-receiver", new Runnable() {
            @Override
            public void run() {
                accept();
            }
        });
        thread("cast-events", new Runnable() {
            @Override
            public void run() {
                events();
            }
        });
    }

    public String location() {
        return "http://" + route.address().getHostAddress() + ":" + server.getLocalPort() + "/device.xml";
    }

    private static void thread(String name, Runnable r) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        t.start();
    }

    /** Someone on a home network, and not on the internet. On this computer only if we are, too; on Tailscale, only others there. */
    static boolean near(InetAddress a, InetAddress own) {
        if (Typed.tailnet(own)) return Typed.tailnet(a);
        return a.getAddress().length == 4 && (a.isSiteLocalAddress() || a.isLinkLocalAddress() || a.isLoopbackAddress() && own.isLoopbackAddress());
    }

    @Override
    public void close() {
        closed = true;
        if (announcer != null) announcer.close();
        quiet(server);
        List<Socket> l;
        synchronized (open) {
            l = new ArrayList<Socket>(open);
        }
        for (Socket s : l) quiet(s);
        synchronized (subscribers) {
            subscribers.clear();
            subscribers.notifyAll();
        }
    }

    private static void quiet(Closeable c) {
        try {
            c.close();
        } catch (IOException ignored) {
        }
    }

    // ------------------------------------------------------------------ http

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
            synchronized (open) {
                if (closed || open.size() >= MAX_CONNECTIONS || !near(s.getInetAddress(), route.address())) {
                    quiet(s);
                    continue;
                }
                open.add(s);
            }
            thread("cast-command", new Runnable() {
                @Override
                public void run() {
                    try {
                        answer(s);
                    } catch (IOException | RuntimeException ignored) {          // hung up, or nonsense
                    } finally {
                        synchronized (open) {
                            open.remove(s);
                        }
                        quiet(s);
                    }
                }
            });
        }
    }

    private static void reply(Socket s, String status, String headers, String body) throws IOException {
        byte[] b = body.getBytes(LanHttp.UTF8);
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(("HTTP/1.1 " + status + "\r\nServer: " + SERVER + "\r\n" + headers + (b.length > 0 ? "Content-Type: text/xml; charset=\"utf-8\"\r\n" : "")
                + "Content-Length: " + b.length + "\r\nConnection: close\r\n\r\n").getBytes(LanHttp.UTF8));
        o.write(b);
        s.getOutputStream().write(o.toByteArray());
        s.getOutputStream().flush();
        s.shutdownOutput();
    }

    private void answer(Socket s) throws IOException {
        s.setTcpNoDelay(true);
        InputStream in = new BufferedInputStream(s.getInputStream(), 4096);
        String[] lines = MediaServer.head(s, in);
        String[] q = lines[0].split(" ");
        Map<String, String> h = new HashMap<String, String>();
        for (String l : lines) {
            int c = l.indexOf(':');
            if (c > 0) h.put(l.substring(0, c).trim().toLowerCase(Locale.ROOT), l.substring(c + 1).trim());
        }
        String own = route.address().getHostAddress() + ":" + server.getLocalPort(), to = h.get("host");
        // web pages in someone's browser have no business here, whatever name they reach us under
        if (q.length != 3 || !q[2].startsWith("HTTP/1.") || h.containsKey("origin") || to != null && !to.equals(own)) {
            reply(s, "400 Bad Request", "", "");
            return;
        }
        String path = q[1];
        if (path.startsWith("http://" + own)) path = path.substring(7 + own.length());
        if (q[0].equals("GET")) {
            String x = path.equals("/device.xml") ? description() : path.equals("/avt.xml") ? scpd(AVT_ACTIONS) : path.equals("/rc.xml") ? scpd(RC_ACTIONS)
                    : path.equals("/cm.xml") ? scpd(CM_ACTIONS) : null;
            reply(s, x == null ? "404 Not Found" : "200 OK", "", x == null ? "" : x);
        } else if (q[0].equals("POST")) {
            String type = path.equals("/avt") ? AVT : path.equals("/rc") ? RC : path.equals("/cm") ? CM : null, action = h.get("soapaction");
            byte[] body = body(s, in, h.get("content-length"));
            if (type == null || action == null || body == null) {
                reply(s, type == null ? "404 Not Found" : "400 Bad Request", "", "");
                return;
            }
            soap(s, type, action.replace("\"", "").trim(), body, h.get("user-agent"));
        } else if (q[0].equals("SUBSCRIBE") || q[0].equals("UNSUBSCRIBE")) {
            subscribe(s, q[0].equals("SUBSCRIBE"), path, h);
        } else reply(s, "405 Method Not Allowed", "Allow: GET, POST, SUBSCRIBE, UNSUBSCRIBE\r\n", "");
    }

    private static byte[] body(Socket s, InputStream in, String length) throws IOException {
        if (length == null || !length.matches("\\d{1,6}") || Integer.parseInt(length) > MAX_BODY) return null;
        byte[] b = new byte[Integer.parseInt(length)];
        long until = System.nanoTime() + BODY_MS * 1000000L;
        for (int at = 0; at < b.length; ) {
            long ms = (until - System.nanoTime()) / 1000000L;
            if (ms <= 0) throw new IOException("slow request");
            s.setSoTimeout((int) ms);
            int n = in.read(b, at, b.length - at);
            if (n < 0) throw new IOException("request ends early");
            at += n;
        }
        return b;
    }

    private String description() {
        StringBuilder b = new StringBuilder("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<root xmlns=\"urn:schemas-upnp-org:device-1-0\"><specVersion><major>1</major><minor>0</minor></specVersion><device>"
                + "<deviceType>" + DEVICE + "</deviceType><friendlyName>" + Xml.escape(name) + "</friendlyName><manufacturer>Florics</manufacturer><modelName>Florics</modelName>"
                + "<modelNumber>1</modelNumber><UDN>" + Xml.escape(id) + "</UDN><dlna:X_DLNADOC xmlns:dlna=\"urn:schemas-dlna-org:device-1-0\">DMR-1.50</dlna:X_DLNADOC><serviceList>");
        String[][] l = {{AVT, "AVTransport", "avt"}, {RC, "RenderingControl", "rc"}, {CM, "ConnectionManager", "cm"}};
        for (String[] x : l) b.append("<service><serviceType>").append(x[0]).append("</serviceType><serviceId>urn:upnp-org:serviceId:").append(x[1]).append("</serviceId><SCPDURL>/")
                .append(x[2]).append(".xml</SCPDURL><controlURL>/").append(x[2]).append("</controlURL><eventSubURL>/").append(x[2]).append("</eventSubURL></service>");
        return b.append("</serviceList></device></root>").toString();
    }

    private static String scpd(String[] actions) {
        StringBuilder b = new StringBuilder("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<scpd xmlns=\"urn:schemas-upnp-org:service-1-0\"><specVersion><major>1</major><minor>0</minor></specVersion><actionList>");
        Map<String, Boolean> vars = new LinkedHashMap<String, Boolean>();
        for (String a : actions) {
            String[] p = a.split("\\|");
            b.append("<action><name>").append(p[0]).append("</name><argumentList>");
            for (int i = 1; i < p.length; i++) {
                int c = p[i].indexOf(':');
                String v = p[i].substring(c + 1);
                vars.put(v, true);
                b.append("<argument><name>").append(p[i], 1, c).append("</name><direction>").append(p[i].charAt(0) == '>' ? "in" : "out")
                        .append("</direction><relatedStateVariable>").append(v).append("</relatedStateVariable></argument>");
            }
            b.append("</argumentList></action>");
        }
        b.append("</actionList><serviceStateTable>");
        if (actions != CM_ACTIONS) b.append("<stateVariable sendEvents=\"yes\"><name>LastChange</name><dataType>string</dataType></stateVariable>");
        for (String v : vars.keySet()) {
            boolean number = v.endsWith("ID") || v.equals("Volume") || v.endsWith("Track") || v.endsWith("Tracks") || v.endsWith("CounterPosition");
            boolean told = v.equals("SinkProtocolInfo") || v.equals("SourceProtocolInfo") || v.equals("CurrentConnectionIDs");
            b.append("<stateVariable sendEvents=\"").append(told ? "yes" : "no").append("\"><name>").append(v).append("</name><dataType>")
                    .append(v.equals("Volume") ? "ui2" : v.equals("Mute") ? "boolean" : number ? "i4" : "string").append("</dataType>");
            if (v.equals("Volume")) b.append("<allowedValueRange><minimum>0</minimum><maximum>100</maximum><step>1</step></allowedValueRange>");
            String[] some = v.equals("TransportState") ? new String[]{"STOPPED", "PLAYING", "TRANSITIONING", "PAUSED_PLAYBACK", "NO_MEDIA_PRESENT"}
                    : v.equals("A_ARG_TYPE_SeekMode") ? new String[]{"REL_TIME", "ABS_TIME", "TRACK_NR"} : v.equals("A_ARG_TYPE_Channel") ? new String[]{"Master"} : new String[0];
            if (some.length > 0) {
                b.append("<allowedValueList>");
                for (String x : some) b.append("<allowedValue>").append(x).append("</allowedValue>");
                b.append("</allowedValueList>");
            }
            b.append("</stateVariable>");
        }
        return b.append("</serviceStateTable></scpd>").toString();
    }

    // ------------------------------------------------------------------ commands

    private void soap(Socket s, String type, String action, byte[] body, String agent) throws IOException {
        String env = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>";
        try {
            if (!action.startsWith(type + "#")) throw new Fault(401);
            action = action.substring(type.length() + 1);
            Map<String, String> in = new HashMap<String, String>();
            try {
                Xml.Node b = Xml.parse(body).find("Body");
                if (b == null || b.kids.isEmpty() || !b.kids.get(0).name.equals(action)) throw new Fault(402);
                for (Xml.Node k : b.kids.get(0).kids) in.put(k.name, k.text());
            } catch (IOException e) {
                throw new Fault(402);
            }
            String[] out = type.equals(AVT) ? transport(action, in, s.getInetAddress(), agent != null && agent.startsWith("Florics")) : type.equals(RC) ? rendering(action, in) : connection(action);
            StringBuilder b = new StringBuilder(env).append("<u:").append(action).append("Response xmlns:u=\"").append(type).append("\">");
            for (int i = 0; i < out.length; i += 2) b.append('<').append(out[i]).append('>').append(Xml.escape(out[i + 1])).append("</").append(out[i]).append('>');
            reply(s, "200 OK", "EXT:\r\n", b.append("</u:").append(action).append("Response></s:Body></s:Envelope>").toString());
        } catch (Fault e) {
            reply(s, "500 Internal Server Error", "EXT:\r\n", env + "<s:Fault><faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring><detail><UPnPError xmlns=\"urn:schemas-upnp-org:control-1-0\"><errorCode>"
                    + e.code + "</errorCode><errorDescription>Error</errorDescription></UPnPError></detail></s:Fault></s:Body></s:Envelope>");
        }
    }

    private static String get(Map<String, String> m, String k) throws Fault {
        String v = m.get(k);
        if (v == null) throw new Fault(402);
        return v;
    }

    private static void instance(Map<String, String> m) throws Fault {
        if (!get(m, "InstanceID").equals("0")) throw new Fault(718);
    }

    /** With milliseconds: that is what lets lyrics follow word by word. */
    private static String time(long ms) {
        return Control.time(ms) + String.format(Locale.US, ".%03d", Math.max(0, ms) % 1000);
    }

    /** What plays now, as the protocol sees it. */
    private Status status() {
        return started ? host.status() : new Status(Status.STOPPED, false, 0, item == null ? 0 : item.durationMs);
    }

    private synchronized String[] transport(String action, Map<String, String> in, InetAddress peer, boolean florics) throws Fault {
        instance(in);
        Status st = status();
        long dur = st.durationMs > 0 ? st.durationMs : item == null ? 0 : item.durationMs;
        String uri = item == null ? "" : item.uri, meta = item == null ? "" : item.meta;
        switch (action) {
            case "SetAVTransportURI":
                String u = get(in, "CurrentURI");
                Item next = u.isEmpty() ? null : item(u, in.get("CurrentURIMetaData"), peer, florics);
                if (started) host.stop();
                item = next;
                started = false;
                return new String[0];
            case "Play":
                if (item == null) throw new Fault(701);
                if (!started || st.state == Status.STOPPED) {
                    started = true;
                    host.start(item);
                } else if (st.state == Status.PAUSED) host.play();
                return new String[0];
            case "Pause":
                if (st.state == Status.PAUSED) return new String[0];
                if (st.state != Status.PLAYING) throw new Fault(701);
                host.pause();
                return new String[0];
            case "Stop":
                if (started) host.stop();
                started = false;
                return new String[0];
            case "Seek":
                String unit = get(in, "Unit"), to = get(in, "Target");
                if (unit.equals("TRACK_NR")) to = "0:00:00";
                else if (!unit.equals("REL_TIME") && !unit.equals("ABS_TIME")) throw new Fault(710);
                long ms = Control.parseTime(to);
                if (ms < 0 || dur > 0 && ms > dur) throw new Fault(711);
                if (st.state != Status.PLAYING && st.state != Status.PAUSED) throw new Fault(701);
                host.seek(ms);
                return new String[0];
            case "Next":
            case "Previous": throw new Fault(711);              // there is only the one song
            case "GetTransportInfo":
                return new String[]{"CurrentTransportState", item == null ? "NO_MEDIA_PRESENT" : STATES[st.state], "CurrentTransportStatus", st.error ? "ERROR_OCCURRED" : "OK", "CurrentSpeed", "1"};
            case "GetPositionInfo":
                return new String[]{"Track", item == null ? "0" : "1", "TrackDuration", time(dur), "TrackMetaData", meta, "TrackURI", uri, "RelTime", time(st.ms), "AbsTime", time(st.ms),
                        "RelCount", "2147483647", "AbsCount", "2147483647"};
            case "GetMediaInfo":
                return new String[]{"NrTracks", item == null ? "0" : "1", "MediaDuration", time(dur), "CurrentURI", uri, "CurrentURIMetaData", meta, "NextURI", "NOT_IMPLEMENTED",
                        "NextURIMetaData", "NOT_IMPLEMENTED", "PlayMedium", item == null ? "NONE" : "NETWORK", "RecordMedium", "NOT_IMPLEMENTED", "WriteStatus", "NOT_IMPLEMENTED"};
            case "GetDeviceCapabilities": return new String[]{"PlayMedia", "NONE,NETWORK", "RecMedia", "NOT_IMPLEMENTED", "RecQualityModes", "NOT_IMPLEMENTED"};
            case "GetTransportSettings": return new String[]{"PlayMode", "NORMAL", "RecQualityMode", "NOT_IMPLEMENTED"};
            case "GetCurrentTransportActions": return new String[]{"Actions", actions(st)};
            default: throw new Fault(401);
        }
    }

    private String actions(Status st) {
        return item == null ? "" : st.state == Status.PLAYING ? "Pause,Stop,Seek" : st.state == Status.PAUSED ? "Play,Stop,Seek" : st.state == Status.LOADING ? "Stop" : "Play";
    }

    /** A song's address may only lead to a neighbour; to this computer only if it is the one that asks. */
    private URL neighbour(String u, InetAddress peer) {
        if (u.length() > 2000) return null;
        for (int i = 0; i < u.length(); i++) if (u.charAt(i) <= 0x20 || u.charAt(i) == 0x7F) return null;
        try {
            URL x = new URL(u);
            InetAddress a = LanHttp.literal(x.getHost());
            return "http".equals(x.getProtocol()) && x.getUserInfo() == null && a != null && near(a, route.address())
                    && (!a.equals(route.address()) || a.equals(peer)) ? x : null;
        } catch (MalformedURLException e) {
            return null;
        }
    }

    private Item item(String uri, String meta, InetAddress peer, boolean florics) throws Fault {
        URL u = neighbour(uri, peer);
        if (u == null) throw new Fault(716);
        if (meta == null) meta = "";
        String title = "", artist = "", album = "";
        URL cover = null;
        long ms = 0;
        try {
            Xml.Node n = meta.isEmpty() ? null : Xml.parse(meta).find("item");
            if (n != null) {
                title = Renderer.clean(n.text("title"), 300);
                artist = Renderer.clean(n.text("artist").isEmpty() ? n.text("creator") : n.text("artist"), 300);
                album = Renderer.clean(n.text("album"), 300);
                cover = neighbour(n.text("albumArtURI"), peer);
                Matcher d = Pattern.compile("<(?:[\\w-]+:)?res\\b[^>]*\\bduration\\s*=\\s*[\"']([^\"']{1,40})[\"']").matcher(meta);
                if (d.find()) ms = Math.max(0, Control.parseTime(d.group(1)));
            }
        } catch (IOException ignored) {                 // the song may still be fine
        }
        return new Item(u, uri, meta, florics, title, artist, album, cover, ms);
    }

    private synchronized String[] rendering(String action, Map<String, String> in) throws Fault {
        instance(in);
        int v = host.volume();
        if (v > 0) loud = -1;                           // turned up again at the device itself
        switch (action) {
            case "GetVolume": return new String[]{"CurrentVolume", String.valueOf(loud >= 0 ? loud : v)};
            case "SetVolume":
                String d = get(in, "DesiredVolume");
                if (!d.matches("\\d{1,3}") || Integer.parseInt(d) > 100) throw new Fault(601);
                loud = -1;
                host.setVolume(Integer.parseInt(d));
                return new String[0];
            case "GetMute": return new String[]{"CurrentMute", loud >= 0 ? "1" : "0"};
            case "SetMute":
                String m = get(in, "DesiredMute").toLowerCase(Locale.ROOT);
                boolean on = m.equals("1") || m.equals("true") || m.equals("yes");
                if (on && loud < 0) {
                    host.setVolume(0);
                    loud = v;
                } else if (!on && loud >= 0) {
                    host.setVolume(loud);
                    loud = -1;
                }
                return new String[0];
            case "ListPresets": return new String[]{"CurrentPresetNameList", "FactoryDefaults"};
            case "SelectPreset": return new String[0];
            default: throw new Fault(401);
        }
    }

    private String[] connection(String action) throws Fault {
        switch (action) {
            case "GetProtocolInfo": return new String[]{"Source", "", "Sink", sink};
            case "GetCurrentConnectionIDs": return new String[]{"ConnectionIDs", "0"};
            case "GetCurrentConnectionInfo": return new String[]{"RcsID", "0", "AVTransportID", "0", "ProtocolInfo", "", "PeerConnectionManager", "", "PeerConnectionID", "-1",
                    "Direction", "Input", "Status", "OK"};
            default: throw new Fault(401);
        }
    }

    // ------------------------------------------------------------------ telling those who want to be told

    private void subscribe(Socket s, boolean on, String path, Map<String, String> h) throws IOException {
        String sid = h.get("sid"), cb = h.get("callback");
        String t = h.get("timeout");
        Matcher m = Pattern.compile("(?i)second-(\\d{1,6})").matcher(t == null ? "" : t);
        int sec = Math.max(60, Math.min(MAX_SECONDS, m.matches() ? Integer.parseInt(m.group(1)) : MAX_SECONDS));
        synchronized (subscribers) {
            Subscriber x = sid == null ? null : subscribers.get(sid);
            if (sid != null && x == null) {
                sid = null;
            } else if (x != null) {
                if (on) x.until = System.nanoTime() + sec * 1000000000L;
                else subscribers.remove(sid);
            } else if (on && cb != null && subscribers.size() < MAX_SUBSCRIBERS && (path.equals("/avt") || path.equals("/rc") || path.equals("/cm"))) {
                Matcher u = Pattern.compile("<([^<>\\s]{1,500})>.*").matcher(cb);
                URL to = u.matches() ? neighbour(u.group(1), s.getInetAddress()) : null;
                if (to != null && s.getInetAddress().equals(LanHttp.literal(to.getHost()))) {       // only to whoever asks, never to others
                    x = new Subscriber();
                    x.service = path;
                    x.sid = sid = "uuid:" + UUID.randomUUID();
                    x.url = to;
                    x.until = System.nanoTime() + sec * 1000000000L;
                    subscribers.put(sid, x);
                }
            }
        }
        if (sid == null) reply(s, "412 Precondition Failed", "", "");
        else reply(s, "200 OK", on ? "SID: " + sid + "\r\nTIMEOUT: Second-" + sec + "\r\n" : "", "");
        synchronized (subscribers) {
            subscribers.notifyAll();
        }
    }

    private String news(String service) {
        if (service.equals("/cm")) return "<e:property><SourceProtocolInfo></SourceProtocolInfo></e:property><e:property><SinkProtocolInfo>" + Xml.escape(sink)
                + "</SinkProtocolInfo></e:property><e:property><CurrentConnectionIDs>0</CurrentConnectionIDs></e:property>";
        String[] v;
        synchronized (this) {
            if (service.equals("/rc")) {
                int now = host.volume();
                v = new String[]{"Volume channel=\"Master\"", String.valueOf(now == 0 && loud >= 0 ? loud : now), "Mute channel=\"Master\"", now == 0 && loud >= 0 ? "1" : "0"};
            } else {
                Status st = status();
                String uri = item == null ? "" : item.uri, meta = item == null ? "" : item.meta, d = time(st.durationMs > 0 ? st.durationMs : item == null ? 0 : item.durationMs);
                v = new String[]{"TransportState", item == null ? "NO_MEDIA_PRESENT" : STATES[st.state], "TransportStatus", st.error ? "ERROR_OCCURRED" : "OK", "CurrentTrack", item == null ? "0" : "1",
                        "NumberOfTracks", item == null ? "0" : "1", "CurrentTrackDuration", d, "CurrentMediaDuration", d, "AVTransportURI", uri, "AVTransportURIMetaData", meta,
                        "CurrentTrackURI", uri, "CurrentTrackMetaData", meta, "CurrentTransportActions", actions(st)};
            }
        }
        StringBuilder b = new StringBuilder("<Event xmlns=\"urn:schemas-upnp-org:metadata-1-0/").append(service.equals("/rc") ? "RCS" : "AVT").append("/\"><InstanceID val=\"0\">");
        for (int i = 0; i < v.length; i += 2) b.append('<').append(v[i]).append(" val=\"").append(Xml.escape(v[i + 1])).append("\"/>");
        return "<e:property><LastChange>" + Xml.escape(b.append("</InstanceID></Event>").toString()) + "</LastChange></e:property>";
    }

    private void events() {
        while (!closed) {
            List<Subscriber> l = new ArrayList<Subscriber>();
            synchronized (subscribers) {
                try {
                    subscribers.wait(subscribers.isEmpty() ? 60000 : 400);
                } catch (InterruptedException e) {
                    return;
                }
                for (Iterator<Subscriber> i = subscribers.values().iterator(); i.hasNext(); ) {
                    Subscriber x = i.next();
                    if (x.until - System.nanoTime() < 0) i.remove();
                    else l.add(x);
                }
            }
            for (Subscriber x : l) {
                if (closed) return;
                String n = news(x.service);
                if (n.equals(x.told)) continue;
                x.told = n;
                try {
                    LanHttp.send(route, "NOTIFY", x.url, "Content-Type: text/xml; charset=\"utf-8\"\r\nNT: upnp:event\r\nNTS: upnp:propchange\r\nSID: " + x.sid + "\r\nSEQ: " + x.seq++ + "\r\n",
                            ("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<e:propertyset xmlns:e=\"urn:schemas-upnp-org:event-1-0\">" + n + "</e:propertyset>").getBytes(LanHttp.UTF8), 16384, 1500, 1500);
                } catch (IOException e) {
                    synchronized (subscribers) {
                        subscribers.remove(x.sid);
                    }
                }
            }
        }
    }

    /** A cover from a neighbour, or null. Blocking. */
    public static byte[] picture(Route route, URL u) {
        if (u == null) return null;
        try {
            LanHttp.Reply r = LanHttp.get(route, u, 8 << 20, 2500, 6000);
            return r.code == 200 && r.body.length > 0 ? r.body : null;
        } catch (IOException e) {
            return null;
        }
    }
}
