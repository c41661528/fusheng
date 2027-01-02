package tw.colin.shengjing;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import tw.colin.shengjing.cast.Route;
import tw.colin.shengjing.cast.Typed;

/** This PC's address on the home network, and sockets that are tied to it. */
final class Lan implements Route {
    /** Adapters that only look like a network: VPNs, virtual machines. */
    private static final String[] NOT_HOME = {"virtual", "hyper-v", "vmware", "vbox", "wsl", "tap-", "wintun", "wireguard", "tailscale", "zerotier", "vpn", "tunnel", "loopback", "bluetooth"};

    private final InetAddress address;

    Lan(InetAddress a) {
        address = a;
    }

    /** null: there is none. florics.lan lets tests stay on this computer. */
    static Lan find() {
        try {
            String fixed = System.getProperty("florics.lan");
            if (fixed != null) return new Lan(InetAddress.getByName(fixed));
            List<InetAddress> l = new ArrayList<>();
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || n.isLoopback() || n.isPointToPoint() || n.isVirtual() || n.getHardwareAddress() == null || !home(n.getDisplayName())) continue;
                for (InetAddress a : Collections.list(n.getInetAddresses())) if (a instanceof Inet4Address && a.isSiteLocalAddress()) l.add(a);
            }
            if (l.isEmpty()) return null;
            InetAddress usual = towardsInternet();
            return new Lan(l.contains(usual) ? usual : l.get(0));
        } catch (IOException e) {
            return null;
        }
    }

    /** This PC on the user's own Tailscale network, or null. */
    static Lan tailnet() {
        try {
            String fixed = System.getProperty("florics.tailnet");
            if (fixed != null) return new Lan(InetAddress.getByName(fixed));
            if (System.getProperty("florics.lan") != null) return null;
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || !String.valueOf(n.getDisplayName()).toLowerCase(Locale.ROOT).contains("tailscale")) continue;
                for (InetAddress a : Collections.list(n.getInetAddresses())) if (Typed.tailnet(a)) return new Lan(a);
            }
        } catch (IOException ignored) {
        }
        return null;
    }

    private static boolean home(String adapter) {
        String s = String.valueOf(adapter).toLowerCase(Locale.ROOT);
        for (String x : NOT_HOME) if (s.contains(x)) return false;
        return true;
    }

    /** Which of our addresses Windows would use; "connecting" UDP sends nothing. */
    private static InetAddress towardsInternet() {
        try (DatagramSocket s = new DatagramSocket()) {
            s.connect(new InetSocketAddress(InetAddress.getByAddress(new byte[]{(byte) 192, 0, 2, 1}), 9));
            return s.getLocalAddress();
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    @Override
    public InetAddress address() {
        return address;
    }

    @Override
    public Socket socket() throws IOException {
        Socket s = new Socket();
        try {
            s.bind(new InetSocketAddress(address, 0));
            return s;
        } catch (IOException e) {
            s.close();
            throw e;
        }
    }

    @Override
    public DatagramSocket udp() throws IOException {
        MulticastSocket s = new MulticastSocket(new InetSocketAddress(address, 0));
        try {
            s.setNetworkInterface(NetworkInterface.getByInetAddress(address));
            s.setTimeToLive(4);
            return s;
        } catch (IOException e) {
            s.close();
            throw e;
        }
    }
}
