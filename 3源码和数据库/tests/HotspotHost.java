package studio.slidebranch;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.nio.file.Path;

// Limit this test listener to requests from the host itself, even on a shared Wi-Fi.
public class HotspotHost {
    public static void main(String[] args) throws Exception {
        var ip = (Inet4Address) InetAddress.getByName(System.getenv("SLIDEBRANCH_HOTSPOT_ADDRESS"));
        Main.start(Path.of("."), Integer.parseInt(System.getenv("SLIDEBRANCH_PORT")), new NetworkBinding(ip, -1));
        System.in.read();
        System.exit(0);
    }
}
