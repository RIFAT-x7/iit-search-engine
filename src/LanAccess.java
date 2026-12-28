import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.util.List;

/** One explicitly selected private IPv4 endpoint and its on-link reader policy. */
final class LanAccess {
    private final Inet4Address address;
    private final int port;
    private final int mask;
    private final int network;
    private final String authority;

    private LanAccess(Inet4Address address, int port, int prefixLength) {
        this.address = address;
        this.port = port;
        mask = -1 << (32 - prefixLength);
        network = ipv4Bits(address) & mask;
        authority = address.getHostAddress() + ":" + port;
    }

    static LanAccess configure(String literal, String portText) throws IOException {
        return bindPrivate(privateAddress(literal), parsePort(portText));
    }

    static LanAccess bindPrivate(String literal, int port) throws IOException {
        return bindPrivate(privateAddress(literal), port);
    }

    private static LanAccess bindPrivate(Inet4Address address, int port) throws IOException {
        NetworkInterface adapter = NetworkInterface.getByInetAddress(address);
        if (adapter == null || !adapter.isUp() || adapter.isLoopback()) {
            throw new IllegalArgumentException("LAN address must belong to an active local interface.");
        }
        for (var entry : adapter.getInterfaceAddresses()) {
            int prefix = entry.getNetworkPrefixLength();
            if (address.equals(entry.getAddress()) && prefix >= 1 && prefix <= 30) {
                return new LanAccess(address, port, prefix);
            }
        }
        throw new IllegalArgumentException("LAN address requires an IPv4 subnet with multiple hosts.");
    }

    private static Inet4Address privateAddress(String literal) throws IOException {
        String[] parts = literal.split("\\.", -1);
        if (parts.length != 4) { throw invalidAddress(); }
        byte[] bytes = new byte[4];
        for (int i = 0; i < parts.length; i++) {
            if (!parts[i].matches("0|[1-9][0-9]{0,2}")) { throw invalidAddress(); }
            int octet = Integer.parseInt(parts[i]);
            if (octet > 255) { throw invalidAddress(); }
            bytes[i] = (byte) octet;
        }
        Inet4Address address = (Inet4Address) InetAddress.getByAddress(bytes);
        if (!address.isSiteLocalAddress()) { throw invalidAddress(); }
        return address;
    }

    private static IllegalArgumentException invalidAddress() {
        return new IllegalArgumentException("LAN address must be a private IPv4 literal.");
    }

    private static int parsePort(String value) {
        if (!value.matches("[1-9][0-9]{3,4}")) {
            throw new IllegalArgumentException("LAN port must be between 1024 and 65535, excluding 8080.");
        }
        int port = Integer.parseInt(value);
        if (port < 1024 || port > 65535 || port == 8080) {
            throw new IllegalArgumentException("LAN port must be between 1024 and 65535, excluding 8080.");
        }
        return port;
    }

    private static int ipv4Bits(Inet4Address address) {
        int bits = 0;
        for (byte octet : address.getAddress()) { bits = (bits << 8) | Byte.toUnsignedInt(octet); }
        return bits;
    }

    InetSocketAddress socket() { return new InetSocketAddress(address, port); }

    String origin() { return "http://" + authority; }

    boolean allows(HttpExchange exchange) {
        if (!allowsPeer(exchange)) { return false; }
        if (!List.of(authority).equals(exchange.getRequestHeaders().get("Host"))) { return false; }
        List<String> origins = exchange.getRequestHeaders().get("Origin");
        return origins == null || List.of(origin()).equals(origins);
    }

    boolean allowsPeer(HttpExchange exchange) {
        InetAddress source = exchange.getRemoteAddress().getAddress();
        return source instanceof Inet4Address peer && peer.isSiteLocalAddress()
                && (ipv4Bits(peer) & mask) == network;
    }
}
