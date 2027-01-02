package tw.colin.shengjing.cast;

import java.io.IOException;
import java.net.URL;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** The device's remote control: one method for each thing it is told or asked. Blocking. */
final class Control {
    /** The device understood and said no. */
    static final class Fault extends IOException {
        private static final long serialVersionUID = 1;
        final int code;

        Fault(int code, String what) {
            super(what + ": " + code);
            this.code = code;
        }
    }

    /** What the device is doing. */
    static final class State {
        String transport = "";          // PLAYING, PAUSED_PLAYBACK, STOPPED, TRANSITIONING, NO_MEDIA_PRESENT …
        boolean error;
    }

    static final class Place {
        long ms = -1, durationMs = -1;  // -1: the device doesn't say
        boolean fraction;               // not only whole seconds
        String uri = "";
    }

    private static final int MAX_ANSWER = 256 * 1024;

    private final Route route;
    private final Renderer r;
    private final int connectMs, readMs;

    Control(Route route, Renderer r, int connectMs, int readMs) {
        this.route = route;
        this.r = r;
        this.connectMs = connectMs;
        this.readMs = readMs;
    }

    private Map<String, String> call(Renderer.Service s, String action, String... args) throws IOException {
        StringBuilder b = new StringBuilder("<?xml version=\"1.0\" encoding=\"utf-8\"?>\r\n"
                + "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">"
                + "<s:Body><u:" + action + " xmlns:u=\"" + s.type + "\">");
        for (int i = 0; i < args.length; i += 2)
            b.append('<').append(args[i]).append('>').append(Xml.escape(args[i + 1])).append("</").append(args[i]).append('>');
        b.append("</u:").append(action).append("></s:Body></s:Envelope>");
        LanHttp.Reply a = LanHttp.send(route, "POST", s.control, "Content-Type: text/xml; charset=\"utf-8\"\r\nSOAPACTION: \"" + s.type + "#" + action + "\"\r\n",
                b.toString().getBytes(LanHttp.UTF8), MAX_ANSWER, connectMs, readMs);
        if (a.code != 200) {
            int code = a.code;
            try {
                Xml.Node e = Xml.parse(a.body).find("errorCode");
                if (e != null) code = Integer.parseInt(e.text());
            } catch (IOException | NumberFormatException ignored) {
            }
            throw new Fault(code, action);
        }
        Map<String, String> out = new HashMap<String, String>();
        Xml.Node body = Xml.parse(a.body).find("Body");
        if (body != null && !body.kids.isEmpty()) for (Xml.Node k : body.kids.get(0).kids) out.put(k.name, k.text());
        return out;
    }

    private static String get(Map<String, String> m, String k) {
        String v = m.get(k);
        return v == null ? "" : v;
    }

    /** What the device accepts, as it writes it; empty if it doesn't say. */
    String sink() throws IOException {
        if (r.connection == null) return "";
        try {
            return get(call(r.connection, "GetProtocolInfo"), "Sink");
        } catch (Fault e) {
            return "";
        }
    }

    void setUri(String uri, String meta) throws IOException {
        call(r.transport, "SetAVTransportURI", "InstanceID", "0", "CurrentURI", uri, "CurrentURIMetaData", meta);
    }

    void play() throws IOException {
        call(r.transport, "Play", "InstanceID", "0", "Speed", "1");
    }

    void pause() throws IOException {
        call(r.transport, "Pause", "InstanceID", "0");
    }

    void stop() throws IOException {
        call(r.transport, "Stop", "InstanceID", "0");
    }

    void seek(long ms) throws IOException {
        call(r.transport, "Seek", "InstanceID", "0", "Unit", "REL_TIME", "Target", time(ms));
    }

    State state() throws IOException {
        Map<String, String> m = call(r.transport, "GetTransportInfo", "InstanceID", "0");
        State s = new State();
        s.transport = get(m, "CurrentTransportState").toUpperCase(Locale.ROOT);
        s.error = get(m, "CurrentTransportStatus").toUpperCase(Locale.ROOT).startsWith("ERROR");
        return s;
    }

    Place place() throws IOException {
        Map<String, String> m = call(r.transport, "GetPositionInfo", "InstanceID", "0");
        Place p = new Place();
        String t = get(m, "RelTime");
        p.ms = parseTime(t);
        p.fraction = p.ms > 0 && p.ms % 1000 != 0;
        p.durationMs = parseTime(get(m, "TrackDuration"));
        p.uri = get(m, "TrackURI");
        return p;
    }

    boolean hasVolume() {
        return r.rendering != null;
    }

    int volume() throws IOException {
        try {
            return Integer.parseInt(get(call(r.rendering, "GetVolume", "InstanceID", "0", "Channel", "Master"), "CurrentVolume"));
        } catch (NumberFormatException e) {
            throw new Fault(0, "GetVolume");
        }
    }

    void setVolume(int v) throws IOException {
        call(r.rendering, "SetVolume", "InstanceID", "0", "Channel", "Master", "DesiredVolume", String.valueOf(v));
    }

    /** The highest volume the device knows; 100 unless it says something else. */
    int maxVolume() {
        URL u = r.rendering == null ? null : r.rendering.scpd;
        if (u == null) return 100;
        try {
            Xml.Node t = Xml.parse(LanHttp.get(route, u, MAX_ANSWER, connectMs, readMs).body).find("serviceStateTable");
            if (t != null) for (Xml.Node v : t.kids) {
                Xml.Node range = v.text("name").equals("Volume") ? v.child("allowedValueRange") : null;
                if (range == null) continue;
                int max = Integer.parseInt(range.text("maximum"));
                if (max > 0 && max <= 10000) return max;
            }
        } catch (IOException | NumberFormatException ignored) {
        }
        return 100;
    }

    /** H:MM:SS; the fraction stays away, some devices refuse it. */
    static String time(long ms) {
        long s = Math.max(0, ms) / 1000;
        return String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60);
    }

    /** H+:MM:SS[.F+]; -1 for NOT_IMPLEMENTED and everything else. */
    static long parseTime(String t) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d{1,4}):(\\d{1,2}):(\\d{1,2})(?:\\.(\\d{1,9})(?:/\\d+)?)?").matcher(t.trim());
        if (!m.matches()) return -1;
        long ms = (Long.parseLong(m.group(1)) * 3600 + Long.parseLong(m.group(2)) * 60 + Long.parseLong(m.group(3))) * 1000;
        if (m.group(4) != null && t.indexOf('/') < 0) ms += Long.parseLong((m.group(4) + "000").substring(0, 3));
        return ms;
    }
}
