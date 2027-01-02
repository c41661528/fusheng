package tw.colin.shengjing.cast;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.URL;
import java.util.Locale;

/** A Florics on another device whose address someone typed in, because a search doesn't reach it (Tailscale carries none). */
public final class Typed {
    public final String host;
    public final int port;

    private Typed(String host, int port) {
        this.host = host;
        this.port = port;
    }

    /** "100.101.102.103", "my-pc" or "my-pc.tail1234.ts.net", each with ":port" if it isn't the usual one; null for anything else. */
    public static Typed parse(String s) {
        s = s.trim().toLowerCase(Locale.ROOT);
        int c = s.indexOf(':'), port = Receiver.PORT;
        if (c >= 0) {
            if (!s.substring(c + 1).matches("\\d{1,5}")) return null;
            port = Integer.parseInt(s.substring(c + 1));
            s = s.substring(0, c);
        }
        boolean numbers = s.matches("[0-9.]*");
        if (port < 1 || port > 65535 || s.length() > 253 || (numbers ? LanHttp.literal(s) == null : !s.matches("[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)*"))) return null;
        return new Typed(s, port);
    }

    @Override
    public String toString() {
        return port == Receiver.PORT ? host : host + ":" + port;
    }

    /** 100.64.0.0/10. Mobile networks use it as well, so this alone doesn't tell that it is Tailscale. */
    public static boolean tailnet(InetAddress a) {
        byte[] b = a.getAddress();
        return b.length == 4 && b[0] == 100 && (b[1] & 0xC0) == 64;
    }

    /** Blocking. The device's address, if it is one at home or on Tailscale; throws otherwise. */
    public InetAddress resolve() throws IOException {
        for (InetAddress a : InetAddress.getAllByName(host))
            if (a instanceof Inet4Address && (tailnet(a) || a.isSiteLocalAddress() || a.isLoopbackAddress() && host.startsWith("127."))) return a;
        throw new IOException("not a private address");
    }

    /** Blocking. Asks the device there who it is. */
    public Renderer load(Route r, InetAddress a) throws IOException {
        return Renderer.load(r, new URL("http://" + a.getHostAddress() + ":" + port + "/device.xml"), 6000, 8000);
    }
}
