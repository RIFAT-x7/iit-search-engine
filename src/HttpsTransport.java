import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

final class HttpsTransport {
    private static final String BIND = "IIT_HTTPS_BIND";
    private static final String PORT = "IIT_HTTPS_PORT";
    private static final String HOST = "IIT_HTTPS_HOST";
    private static final String KEYSTORE = "IIT_HTTPS_KEYSTORE";
    private static final String PASSWORD_FILE = "IIT_HTTPS_PASSWORD_FILE";
    private static final String AUTH = "IIT_HTTPS_AUTH";
    private static final Set<String> SETTINGS = Set.of(BIND, PORT, HOST, KEYSTORE, PASSWORD_FILE, AUTH);
    private static final String[] PROTOCOLS = {"TLSv1.3", "TLSv1.2"};
    private static final Set<String> TLS13 = Set.of("TLS_AES_128_GCM_SHA256", "TLS_AES_256_GCM_SHA384",
            "TLS_CHACHA20_POLY1305_SHA256");
    private static final byte[] READY = "OK\n".getBytes(StandardCharsets.US_ASCII);

    private final LanAccess binding;
    private final String authority;
    private final TlsIdentity.Loaded identity;
    private final String[] suites;
    private final boolean authenticated;

    private HttpsTransport(LanAccess binding, String host, TlsIdentity.Loaded identity, boolean authenticated) {
        this.binding = binding;
        int port = binding.socket().getPort();
        this.authority = port == 443 ? host : host + ":" + port;
        this.identity = identity;
        this.authenticated = authenticated;
        var defaults = identity.context().getDefaultSSLParameters();
        String prefix = "TLS_ECDHE_" + identity.keyAlgorithm() + "_WITH_";
        this.suites = Arrays.stream(defaults.getCipherSuites()).filter(suite -> TLS13.contains(suite)
                || suite.equals(prefix + "AES_128_GCM_SHA256") || suite.equals(prefix + "AES_256_GCM_SHA384")
                || suite.equals(prefix + "CHACHA20_POLY1305_SHA256")).toArray(String[]::new);
        if (!List.of(defaults.getProtocols()).containsAll(List.of(PROTOCOLS))
                || Arrays.stream(suites).noneMatch(TLS13::contains)
                || Arrays.stream(suites).noneMatch(suite -> suite.startsWith(prefix))) {
            throw new IllegalArgumentException("The JVM TLS policy does not enable the required protocols and cipher suites.");
        }
    }

    static HttpsTransport configure(Map<String, String> environment) throws ConfigurationException {
        boolean configured = false;
        for (String name : environment.keySet()) {
            if (name.toUpperCase(Locale.ROOT).startsWith("IIT_HTTPS_")) {
                if (!SETTINGS.contains(name)) { throw new ConfigurationException(); }
                configured = true;
            }
        }
        if (!configured) { return null; }
        try {
            String bind = required(environment, BIND);
            int port = port(required(environment, PORT));
            String host = required(environment, HOST).toLowerCase(Locale.ROOT);
            boolean ip = host.matches("[0-9.]+");
            if (ip ? !host.equals(bind) : !dnsName(host)) {
                throw new IllegalArgumentException("Invalid advertised host.");
            }
            LanAccess binding = LanAccess.bindPrivate(bind, port);
            Path keystore = path(required(environment, KEYSTORE));
            Path passwordFile = environment.containsKey(PASSWORD_FILE)
                    ? path(required(environment, PASSWORD_FILE)) : null;
            boolean authenticated = environment.containsKey(AUTH);
            if (authenticated && !"enabled".equals(required(environment, AUTH))) {
                throw new IllegalArgumentException("Unsupported HTTPS authentication setting.");
            }
            return new HttpsTransport(binding, host, TlsIdentity.load(keystore, passwordFile, host, ip), authenticated);
        } catch (IOException | GeneralSecurityException | RuntimeException invalid) {
            // Paths and credential-provider diagnostics are deliberately omitted from startup output.
            throw new ConfigurationException(invalid);
        }
    }

    private static String required(Map<String, String> environment, String name) {
        String value = environment.get(name);
        if (value == null || value.isBlank()) { throw new IllegalArgumentException("Missing HTTPS setting."); }
        return value;
    }

    private static Path path(String setting) {
        Path path = Path.of(setting);
        if (!path.isAbsolute()) { throw new IllegalArgumentException("HTTPS credential paths must be absolute."); }
        return path.normalize();
    }

    private static int port(String value) {
        if (!value.matches("[1-9][0-9]{2,4}")) {
            throw new IllegalArgumentException("Invalid HTTPS port.");
        }
        int port = Integer.parseInt(value);
        if (port != 443 && (port < 1024 || port > 65535 || port == 8080)) {
            throw new IllegalArgumentException("Invalid HTTPS port.");
        }
        return port;
    }

    private static boolean dnsName(String host) {
        if (host.length() > 253) { return false; }
        for (String label : host.split("\\.", -1)) {
            if (!label.matches("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")) { return false; }
        }
        return true;
    }

    InetSocketAddress socket() { return binding.socket(); }

    String origin() { return "https://" + authority; }

    boolean authenticated() { return authenticated; }

    HttpsServer prepare(BooleanSupplier accepting) throws IOException {
        return prepare(accepting, this::readiness);
    }

    HttpsServer prepare(BooleanSupplier accepting, HttpHandler handler) throws IOException {
        HttpsServer server = HttpsServer.create();
        var context = identity.context();
        server.setHttpsConfigurator(new HttpsConfigurator(context) {
            @Override
            public void configure(HttpsParameters parameters) {
                var policy = context.getDefaultSSLParameters();
                policy.setProtocols(PROTOCOLS);
                policy.setCipherSuites(suites);
                policy.setUseCipherSuitesOrder(true);
                parameters.setSSLParameters(policy);
            }
        });
        server.createContext("/", exchange -> {
            try (exchange) {
                var request = exchange.getRequestHeaders();
                List<String> origins = request.get("Origin");
                exchange.getResponseHeaders().set("Cache-Control", "no-store");
                if (!accepting.getAsBoolean()) {
                    reject(exchange, 503, "HTTPS unavailable.");
                } else if (!binding.allowsPeer(exchange) || !List.of(authority).equals(request.get("Host"))
                        || (origins != null && !List.of(origin()).equals(origins))) {
                    reject(exchange, 403, "Request forbidden.");
                } else {
                    handler.handle(exchange);
                }
            }
        });
        return server;
    }

    private void reject(HttpExchange exchange, int status, String message) throws IOException {
        if (authenticated && !"HEAD".equals(exchange.getRequestMethod())) {
            SearchServer.sendJson(exchange, status, "{\"error\":" + SearchServer.jsonString(message) + "}");
        } else {
            exchange.sendResponseHeaders(status, -1);
        }
    }

    void readiness(HttpExchange exchange) throws IOException {
        if (!"/ready".equals(exchange.getRequestURI().toString())) {
            exchange.sendResponseHeaders(404, -1);
        } else if (!"GET".equals(exchange.getRequestMethod())) {
            exchange.getResponseHeaders().set("Allow", "GET");
            exchange.sendResponseHeaders(405, -1);
        } else {
            exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
            exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            exchange.sendResponseHeaders(200, READY.length);
            exchange.getResponseBody().write(READY);
        }
    }

    static final class ConfigurationException extends IOException {
        ConfigurationException() { super("HTTPS configuration or certificate validation failed."); }
        ConfigurationException(Exception cause) {
            super("HTTPS configuration or certificate validation failed.", cause);
        }
    }
}
