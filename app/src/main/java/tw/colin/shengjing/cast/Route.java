package tw.colin.shengjing.cast;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.Socket;

/** The way to the devices: this phone's address on the Wi-Fi, and sockets that go out there and nowhere else. */
public interface Route {
    InetAddress address();

    /** Not connected yet. */
    Socket socket() throws IOException;

    /** Bound to a free port. */
    DatagramSocket udp() throws IOException;
}
