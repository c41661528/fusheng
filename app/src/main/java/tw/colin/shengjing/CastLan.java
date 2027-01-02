package tw.colin.shengjing;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.Socket;

import tw.colin.shengjing.cast.Route;
import tw.colin.shengjing.cast.Typed;

/** The Wi-Fi (or cable) the phone is on, or its Tailscale for a device there. Sockets are tied to it: with a VPN on, or on a Wi-Fi without internet, they would go elsewhere. */
class CastLan implements Route {
    /** For the tests: used instead of a real Wi-Fi. */
    static Route fixed;

    final Network network;
    private final InetAddress address;

    final boolean tailnet;

    private CastLan(Network network, InetAddress address, boolean tailnet) {
        this.network = network;
        this.address = address;
        this.tailnet = tailnet;
    }

    /** The way to this device; null when there is none at the moment. */
    static Route towards(Context c, InetAddress device) {
        if (!Typed.tailnet(device)) return find(c);
        if (fixed != null) return fixed;
        ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return null;
        for (Network n : cm.getAllNetworks()) {
            // only a VPN: the mobile network may well have given the phone an address that looks the same
            NetworkCapabilities nc = cm.getNetworkCapabilities(n);
            LinkProperties lp = nc == null || !nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ? null : cm.getLinkProperties(n);
            if (lp != null) for (LinkAddress l : lp.getLinkAddresses()) if (Typed.tailnet(l.getAddress())) return new CastLan(n, l.getAddress(), true);
        }
        return null;
    }

    /** null when the phone isn't on one. */
    static Route find(Context c) {
        if (fixed != null) return fixed;
        ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return null;
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities nc = cm.getNetworkCapabilities(n);
            if (nc == null || nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    || !nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) continue;
            InetAddress a = address(cm.getLinkProperties(n));
            if (a != null) return new CastLan(n, a, false);
        }
        return null;
    }

    private static InetAddress address(LinkProperties lp) {
        if (lp != null) for (LinkAddress l : lp.getLinkAddresses())
            if (l.getAddress() instanceof Inet4Address && !l.getAddress().isLoopbackAddress()) return l.getAddress();
        return null;
    }

    boolean still(LinkProperties lp) {
        for (LinkAddress l : lp.getLinkAddresses()) if (l.getAddress().equals(address)) return true;
        return false;
    }

    @Override
    public InetAddress address() {
        return address;
    }

    @Override
    public Socket socket() throws IOException {
        try {
            return network.getSocketFactory().createSocket();
        } catch (IOException e) {               // a VPN that lets nothing past it: then the way it allows
            return new Socket();
        }
    }

    @Override
    public DatagramSocket udp() throws IOException {
        MulticastSocket s = new MulticastSocket(new InetSocketAddress(address, 0));
        try {
            network.bindSocket(s);
        } catch (IOException ignored) {
        }
        NetworkInterface i = NetworkInterface.getByInetAddress(address);
        if (i != null) s.setNetworkInterface(i);
        s.setTimeToLive(4);
        return s;
    }
}
