package tw.colin.shengjing;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;

import java.net.InetAddress;
import java.util.Collections;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowConnectivityManager;
import org.robolectric.shadows.ShadowNetwork;
import org.robolectric.shadows.ShadowNetworkCapabilities;
import org.robolectric.shadows.ShadowNetworkInfo;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.util.ReflectionHelpers.ClassParameter;

import tw.colin.shengjing.cast.Route;

/** Which of the phone's networks leads to a device. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class CastWayTest {
    private Context app;
    private ShadowConnectivityManager cm;

    @Before
    public void phone() {
        CastLan.fixed = null;
        app = RuntimeEnvironment.getApplication();
        cm = shadowOf((ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE));
        cm.clearAllNetworks();
    }

    private void network(int id, int type, int transport, String address) throws Exception {
        Network n = ShadowNetwork.newInstance(id);
        cm.addNetwork(n, ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, type, 0, true, NetworkInfo.State.CONNECTED));
        NetworkCapabilities nc = ShadowNetworkCapabilities.newInstance();
        shadowOf(nc).addTransportType(transport);
        cm.setNetworkCapabilities(n, nc);
        LinkProperties lp = new LinkProperties();
        ReflectionHelpers.callInstanceMethod(lp, "setLinkAddresses", ClassParameter.from(java.util.Collection.class, Collections.singletonList(
                ReflectionHelpers.callConstructor(LinkAddress.class, ClassParameter.from(InetAddress.class, InetAddress.getByName(address)), ClassParameter.from(int.class, 24)))));
        cm.setLinkProperties(n, lp);
    }

    private String way(String device) throws Exception {
        Route r = CastLan.towards(app, InetAddress.getByName(device));
        return r == null ? null : r.address().getHostAddress();
    }

    @Test
    public void ways() throws Exception {
        network(1, ConnectivityManager.TYPE_MOBILE, NetworkCapabilities.TRANSPORT_CELLULAR, "100.70.1.2");
        assertNull("the mobile network's address only looks like Tailscale", way("100.101.102.103"));
        assertNull(way("192.168.1.9"));
        network(2, ConnectivityManager.TYPE_VPN, NetworkCapabilities.TRANSPORT_VPN, "10.8.0.2");
        assertNull("another VPN", way("100.101.102.103"));
        network(3, ConnectivityManager.TYPE_VPN, NetworkCapabilities.TRANSPORT_VPN, "100.90.1.2");
        assertEquals("without Wi-Fi", "100.90.1.2", way("100.101.102.103"));
        assertNull("devices at home still need the Wi-Fi", way("192.168.1.9"));
        network(4, ConnectivityManager.TYPE_WIFI, NetworkCapabilities.TRANSPORT_WIFI, "192.168.1.3");
        assertEquals("192.168.1.3", way("192.168.1.9"));
        assertEquals("100.90.1.2", way("100.101.102.103"));
    }
}
