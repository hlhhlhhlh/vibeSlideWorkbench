package studio.slidebranch;

import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.util.Locale;
import studio.slidebranch.shared.Environment;

record NetworkBinding(Inet4Address address, int subnetMask) {
    private static final String LOOPBACK = "127.0.0.1";

    static NetworkBinding loopback() throws IOException {
        return new NetworkBinding((Inet4Address) InetAddress.getByName(LOOPBACK), 0);
    }

    static NetworkBinding fromEnvironment() throws IOException {
        return fromAddress(Environment.get("SLIDEBRANCH_BIND", LOOPBACK).strip());
    }

    static NetworkBinding fromAddress(String input) throws IOException {
        if (!input.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")) {
            throw new IllegalArgumentException("请输入本机无线网卡或以太网的 IPv4 地址。");
        }
        var address = (Inet4Address) InetAddress.getByName(input);
        if (LOOPBACK.equals(address.getHostAddress())) {
            return new NetworkBinding(address, 0);
        }
        if (!address.isSiteLocalAddress()) {
            throw new IllegalArgumentException("局域网协作需要使用本机的私有 IPv4 地址。");
        }
        return privateAddress(address);
    }

    static NetworkBinding automaticLan() throws IOException {
        // The UDP socket asks the OS which interface owns the default route. No packet is sent.
        try (var probe = new DatagramSocket()) {
            var documentationAddress = InetAddress.getByAddress(new byte[] {(byte) 192, 0, 2, 1});
            probe.connect(new InetSocketAddress(documentationAddress, 9));
            if (probe.getLocalAddress() instanceof Inet4Address preferred && preferred.isSiteLocalAddress()) {
                return privateAddress(preferred);
            }
        } catch (IllegalArgumentException | SocketException unavailable) {
            // A local hotspot can have a usable interface without a default route.
        }
        var adapters = NetworkInterface.getNetworkInterfaces();
        while (adapters != null && adapters.hasMoreElements()) {
            var adapter = adapters.nextElement();
            if (!adapter.isUp() || adapter.isLoopback() || adapter.isVirtual()) {
                continue;
            }
            String name = String.valueOf(adapter.getDisplayName()).toLowerCase(Locale.ROOT);
            if (name.matches(".*(virtual|vmware|hyper-v|vbox|loopback|vpn|wsl).*")) {
                continue;
            }
            for (var entry : adapter.getInterfaceAddresses()) {
                int prefix = entry.getNetworkPrefixLength();
                if (entry.getAddress() instanceof Inet4Address address && address.isSiteLocalAddress()
                        && prefix > 0 && prefix <= 32) {
                    return new NetworkBinding(address, -1 << (32 - prefix));
                }
            }
        }
        throw new IOException("请连接可用的 Wi-Fi 或以太网后再生成邀请链接。");
    }

    private static NetworkBinding privateAddress(Inet4Address address) throws SocketException {
        var adapter = NetworkInterface.getByInetAddress(address);
        if (adapter == null || !adapter.isUp()) {
            throw new IllegalArgumentException("本机正在使用的网卡上没有这个 IPv4 地址。");
        }
        for (var entry : adapter.getInterfaceAddresses()) {
            int prefix = entry.getNetworkPrefixLength();
            if (entry.getAddress().equals(address) && prefix > 0 && prefix <= 32) {
                return new NetworkBinding(address, -1 << (32 - prefix));
            }
        }
        throw new IllegalArgumentException("无法确定局域网网卡的子网范围。");
    }

    boolean isLan() {
        return !address.isLoopbackAddress();
    }

    URI url(int port) {
        return URI.create("http://" + address.getHostAddress() + ":" + port + "/");
    }

    boolean permits(HttpExchange exchange) {
        String host = exchange.getRequestHeaders().getFirst("Host");
        if (!isLan()) {
            return host != null && host.matches("(127\\.0\\.0\\.1|localhost)(:[0-9]+)?");
        }
        String ip = address.getHostAddress();
        int port = exchange.getLocalAddress().getPort();
        boolean expectedHost = (ip + ":" + port).equals(host) || (port == 80 && ip.equals(host));
        var remote = exchange.getRemoteAddress().getAddress();
        return expectedHost && remote instanceof Inet4Address
                && (bits(remote) & subnetMask) == (bits(address) & subnetMask);
    }

    private static int bits(InetAddress address) {
        return ByteBuffer.wrap(address.getAddress()).getInt();
    }
}
