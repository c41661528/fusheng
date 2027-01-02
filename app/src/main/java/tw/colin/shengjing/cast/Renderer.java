package tw.colin.shengjing.cast;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;

/** A device that can play: what its description says about it. */
public final class Renderer {
    static final int MAX_DESCRIPTION = 256 * 1024;

    static final class Service {
        final String type;
        final URL control, scpd;

        Service(String type, URL control, URL scpd) {
            this.type = type;
            this.control = control;
            this.scpd = scpd;
        }
    }

    /** id tells devices apart; name is for showing. */
    public final String id, name, model;
    final Service transport, rendering, connection;     // rendering and connection may be missing

    private Renderer(String id, String name, String model, Service transport, Service rendering, Service connection) {
        this.id = id;
        this.name = name;
        this.model = model;
        this.transport = transport;
        this.rendering = rendering;
        this.connection = connection;
    }

    /** Where it is: an address in numbers. */
    public java.net.InetAddress host() {
        return LanHttp.literal(transport.control.getHost());
    }

    static Renderer load(Route r, URL location, int connectMs, int readMs) throws IOException {
        LanHttp.Reply a = LanHttp.get(r, location, MAX_DESCRIPTION, connectMs, readMs);
        if (a.code != 200) throw new IOException("description: " + a.code);
        return parse(a.body, location);
    }

    /** The first device in there that can play something, which may sit inside another one. Throws if there is none. */
    static Renderer parse(byte[] xml, URL location) throws IOException {
        Xml.Node root = Xml.parse(xml);
        URL base = location;
        String b = root.text("URLBase");
        if (!b.isEmpty()) {
            URL u = resolve(location, b);
            if (u != null) base = u;
        }
        Renderer r = find(root, base);
        if (r == null) throw new IOException("not a player");
        return r;
    }

    private static Renderer find(Xml.Node n, URL base) {
        if (n.name.equals("device")) {
            Service avt = service(n, "AVTransport", base);
            if (avt != null) {
                String name = clean(n.text("friendlyName")), model = clean(n.text("modelName")), id = n.text("UDN");
                if (name.isEmpty()) name = model.isEmpty() ? base.getHost() : model;
                return new Renderer(id.isEmpty() || id.length() > 200 ? avt.control.toString() : id, name, model.equals(name) ? "" : model, avt,
                        service(n, "RenderingControl", base), service(n, "ConnectionManager", base));
            }
        }
        for (Xml.Node k : n.kids) {
            Renderer r = find(k, base);
            if (r != null) return r;
        }
        return null;
    }

    private static Service service(Xml.Node device, String kind, URL base) {
        Xml.Node list = device.child("serviceList");
        if (list == null) return null;
        for (Xml.Node s : list.kids) {
            String t = s.text("serviceType");
            if (!t.matches("urn:schemas-upnp-org:service:" + kind + ":\\d{1,2}")) continue;
            URL c = resolve(base, s.text("controlURL"));
            if (c != null) return new Service(t, c, resolve(base, s.text("SCPDURL")));
        }
        return null;
    }

    /** An address on the same device, or null: a description can't send us anywhere else. */
    static URL resolve(URL base, String ref) {
        if (ref.isEmpty() || ref.length() > 1000) return null;
        for (int i = 0; i < ref.length(); i++) if (ref.charAt(i) < 0x20 || ref.charAt(i) == 0x7F) return null;
        try {
            URL u = new URL(base, ref.replace(" ", "%20"));
            return "http".equals(u.getProtocol()) && u.getHost().equals(base.getHost()) && u.getUserInfo() == null ? u : null;
        } catch (MalformedURLException e) {
            return null;
        }
    }

    /** A device's text on one line, without characters that could turn the rest of the line around, and not too long. */
    static String clean(String s) {
        return clean(s, 60);
    }

    static String clean(String s, int max) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length() && b.length() < max; ) {
            int c = s.codePointAt(i);
            i += Character.charCount(c);
            int t = Character.getType(c);
            if (Character.isWhitespace(c) || Character.isSpaceChar(c)) {
                if (b.length() > 0 && b.charAt(b.length() - 1) != ' ') b.append(' ');
            } else if (t != Character.CONTROL && t != Character.FORMAT && t != Character.SURROGATE && t != Character.UNASSIGNED) b.appendCodePoint(c);
        }
        return b.toString().trim();
    }
}
