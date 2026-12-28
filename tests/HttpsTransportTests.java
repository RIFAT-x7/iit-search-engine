import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;
import org.bouncycastle.asn1.pkcs.Pfx;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import java.io.IOException;
import java.net.BindException;
import java.net.Inet4Address;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class HttpsTransportTests {
    private static final String DNS = "iit-transport.example";
    private static final String FILE = "fixture.txt";
    private static final String CONTENT = "private fixture collection marker";
    private static final InetSocketAddress LOCAL = new InetSocketAddress("127.0.0.1", 8080);
    private static int passed;

    public static void main(String[] args) throws Exception {
        if (args.length != 0) {
            runChild(args);
            return;
        }
        String bind = testAddress();
        Path fixtures = Files.createTempDirectory("iit-https-").toAbsolutePath();
        try {
            Path password = secret(fixtures.resolve("password.txt"), UUID.randomUUID() + "\r\n");
            Path store = signedIdentity(fixtures, password, bind);
            var valid = new Credentials(store, password);
            int port = freePort(bind);
            SSLContext trust = trust(fixtures.resolve("issuer.p12"), password, "issuer");
            certificateChecks(fixtures, bind, port, valid);
            transportChecks(bind, port, valid, trust);
            lifecycle(fixtures, bind, valid, trust);
            System.out.println("HTTPS transport tests passed: " + passed);
        } finally {
            try (var paths = Files.walk(fixtures)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) { Files.delete(path); }
            }
        }
    }

    private static void certificateChecks(Path root, String bind, int port, Credentials credentials) throws Exception {
        Map<String, String> valid = configuration(bind, port, bind, credentials);
        check(HttpsTransport.configure(Map.of()) == null, "HTTPS is disabled with no explicit settings");
        check(HttpsTransport.configure(valid).socket().equals(new InetSocketAddress(bind, port)),
                "valid CA-issued IP identity on selected private interface");
        check(HttpsTransport.configure(configuration(bind, port, DNS.toUpperCase(java.util.Locale.ROOT), credentials))
                .origin().equals("https://" + DNS + ":" + port), "exact DNS SAN and canonical authority");
        expectConfig(Map.of("IIT_HTTPS_PORT", Integer.toString(port)), "incomplete configuration");
        expectConfig(changed(valid, "IIT_HTTPS_PROTOCOLS", "TLSv1"), "unsupported HTTPS setting");
        expectConfig(changed(valid, "IIT_HTTPS_PASSWORD", "fixture-value"), "inline password setting");
        expectConfig(changed(valid, "IIT_HTTPS_BIND", "0.0.0.0"), "wildcard bind");
        expectConfig(changed(valid, "IIT_HTTPS_BIND", "127.0.0.1"), "loopback bind");
        expectConfig(changed(valid, "IIT_HTTPS_BIND", "203.0.113.1"), "public interface address");
        expectConfig(changed(valid, "IIT_HTTPS_HOST", "192.0.2.1"), "advertised IPv4 differing from bind");
        expectConfig(changed(valid, "IIT_HTTPS_HOST", "*.example"), "wildcard DNS configuration");
        expectConfig(changed(valid, "IIT_HTTPS_HOST", "unlisted.example"), "DNS SAN mismatch");
        expectConfig(changed(valid, "IIT_HTTPS_PORT", "0"), "implicit port");
        expectConfig(changed(valid, "IIT_HTTPS_PORT", "8080"), "loopback service port reserved");
        expectConfig(changed(valid, "IIT_HTTPS_PORT", "65536"), "out-of-range port");
        expectConfig(changed(valid, "IIT_HTTPS_KEYSTORE", "relative.p12"), "relative credential path");
        expectConfig(changed(valid, "IIT_HTTPS_KEYSTORE", root.resolve("absent.p12").toString()), "missing certificate");
        expectConfig(changed(valid, "IIT_HTTPS_PASSWORD_FILE", root.resolve("absent.txt").toString()), "missing password file");
        Path wrong = secret(root.resolve("wrong.txt"), UUID.randomUUID().toString());
        expectConfig(changed(valid, "IIT_HTTPS_PASSWORD_FILE", wrong.toString()), "incorrect keystore password");
        Path invalid = secret(root.resolve("invalid.p12"), "invalid PKCS12 test fixture");
        expectConfig(changed(valid, "IIT_HTTPS_KEYSTORE", invalid.toString()), "invalid PKCS12 content");
        Path multiline = secret(root.resolve("multiline.txt"), "first\nsecond\n");
        expectConfig(changed(valid, "IIT_HTTPS_PASSWORD_FILE", multiline.toString()), "multiline password file");

        Path noMac = root.resolve("without-integrity.p12");
        Pfx original = Pfx.getInstance(Files.readAllBytes(credentials.store()));
        writeSecret(noMac, new Pfx(original.getAuthSafe(), null).getEncoded());
        expectConfig(changed(valid, "IIT_HTTPS_KEYSTORE", noMac.toString()), "PKCS12 without MAC");

        Path password = credentials.password();
        expiredVariant(root, valid, password, bind, "expired", "2020/01/01 00:00:00");
        expiredVariant(root, valid, password, bind, "not-yet-valid", "+1d");
        Path noSan = variant(root, password, "cn-only", bind, "eku=serverAuth", "ku=digitalSignature");
        expectConfig(changed(valid, "IIT_HTTPS_KEYSTORE", noSan.toString()), "CN without SAN");
        Path wrongAddress = variant(root, password, "wrong-ip", bind, "san=ip:192.0.2.5",
                "eku=serverAuth", "ku=digitalSignature");
        expectConfig(changed(valid, "IIT_HTTPS_KEYSTORE", wrongAddress.toString()), "IP SAN mismatch");
        Path dnsOnly = variant(root, password, "dns-only", bind, "san=dns:" + DNS,
                "eku=serverAuth", "ku=digitalSignature");
        expectConfig(changed(valid, "IIT_HTTPS_KEYSTORE", dnsOnly.toString()), "IP requires an IP SAN");
        ecDnsHandshake(bind, password, dnsOnly);
        Path wrongEku = variant(root, password, "client-only", bind, "san=ip:" + bind,
                "eku=clientAuth", "ku=digitalSignature");
        expectConfig(changed(valid, "IIT_HTTPS_KEYSTORE", wrongEku.toString()), "wrong extended key usage");
        Path wrongUsage = variant(root, password, "wrong-usage", bind, "san=ip:" + bind,
                "eku=serverAuth", "ku=keyAgreement");
        expectConfig(changed(valid, "IIT_HTTPS_KEYSTORE", wrongUsage.toString()), "missing digital signature key usage");
        Path caLeaf = variant(root, password, "ca-leaf", bind, "san=ip:" + bind, "eku=serverAuth",
                "ku=digitalSignature,keyCertSign", "bc=ca:true");
        expectConfig(changed(valid, "IIT_HTTPS_KEYSTORE", caLeaf.toString()), "CA certificate cannot act as a leaf");
        char[] pass = Files.readString(password).stripTrailing().toCharArray();
        try {
            KeyStore source = load(credentials.store(), pass);
            KeyStore certOnly = KeyStore.getInstance("PKCS12");
            certOnly.load(null, null);
            certOnly.setCertificateEntry("certificate", source.getCertificate("leaf"));
            Path noKey = root.resolve("certificate-only.p12");
            save(certOnly, noKey, pass);
            expectConfig(changed(valid, "IIT_HTTPS_KEYSTORE", noKey.toString()), "certificate without a private key");

            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            var otherKey = generator.generateKeyPair().getPrivate();
            Path mismatched = root.resolve("different-key.p12");
            certOnly.setKeyEntry("leaf", otherKey, pass, source.getCertificateChain("leaf"));
            save(certOnly, mismatched, pass);
            expectConfig(changed(valid, "IIT_HTTPS_KEYSTORE", mismatched.toString()), "private key does not match leaf");

            source.setKeyEntry("extra", source.getKey("leaf", pass), pass, source.getCertificateChain("leaf"));
            Path ambiguous = root.resolve("multiple-keys.p12");
            save(source, ambiguous, pass);
            expectConfig(changed(valid, "IIT_HTTPS_KEYSTORE", ambiguous.toString()), "multiple private keys are refused");
        } finally {
            Arrays.fill(pass, '\0');
        }
    }

    private static void ecDnsHandshake(String bind, Path password, Path store) throws Exception {
        int port = freePort(bind);
        var transport = HttpsTransport.configure(configuration(bind, port, DNS, new Credentials(store, password)));
        SSLContext trust = trust(store, password, "leaf");
        var listener = SearchServer.Listener.prepare(transport.prepare(() -> true));
        try {
            listener.start(transport.socket());
            Response response = request(trust, bind, port, DNS, "TLSv1.2", "GET", "/ready", DNS + ":" + port, "");
            check(response.status() == 200 && response.protocol().equals("TLSv1.2"),
                    "EC identity with a DNS-only SAN negotiates verified TLS 1.2");
        } finally {
            listener.stop();
            listener.awaitTermination();
        }
        checkFree(transport.socket(), "DNS HTTPS port is released");
    }

    private static void transportChecks(String bind, int port, Credentials credentials, SSLContext trust) throws Exception {
        HttpsTransport transport = HttpsTransport.configure(configuration(bind, port, bind, credentials));
        var gate = new AtomicBoolean();
        HttpsServer server = transport.prepare(gate::get);
        var parameters = new CapturedParameters(server.getHttpsConfigurator());
        server.getHttpsConfigurator().configure(parameters);
        check(List.of(parameters.policy.getProtocols()).equals(List.of("TLSv1.3", "TLSv1.2")),
                "server enables exactly TLS 1.3 and 1.2");
        check(Arrays.stream(parameters.policy.getCipherSuites()).allMatch(suite -> suite.contains("_GCM_")
                || suite.contains("CHACHA20_POLY1305")), "cipher allowlist is AEAD");
        check(Arrays.stream(parameters.policy.getCipherSuites()).filter(suite -> suite.contains("_WITH_"))
                .allMatch(suite -> suite.startsWith("TLS_ECDHE_RSA_WITH_")), "TLS 1.2 uses ECDHE with the configured key");
        check(parameters.policy.getUseCipherSuitesOrder(), "server prefers its configured cipher order");
        SearchServer.Listener listener = SearchServer.Listener.prepare(server);
        try {
            listener.start(transport.socket());
            String authority = bind + ":" + port;
            check(request(trust, bind, port, bind, "TLSv1.3", "GET", "/ready", authority, "").status() == 503,
                    "readiness is closed before publication");
            gate.set(true);
            Response modern = request(trust, bind, port, bind, "TLSv1.3", "GET", "/ready", authority, "");
            check(modern.status() == 200 && modern.body().equals("OK\n"), "TLS 1.3 verified readiness");
            check(modern.protocol().equals("TLSv1.3"), "negotiated TLS 1.3");
            check(modern.headers().toLowerCase(java.util.Locale.ROOT).contains("cache-control: no-store"),
                    "readiness responses forbid caching");
            Response fallback = request(trust, bind, port, bind, "TLSv1.2", "GET", "/ready", authority, "");
            check(fallback.status() == 200 && fallback.protocol().equals("TLSv1.2"), "verified TLS 1.2 interoperability");
            expect(SSLException.class, () -> request(trust, bind, port, bind, "TLSv1.1", "GET", "/ready", authority, ""),
                    "obsolete TLS negotiation fails");
            expect(SSLException.class, () -> request(SSLContext.getDefault(), bind, port, bind,
                    "TLSv1.3", "GET", "/ready", authority, ""), "untrusted issuer is rejected by a verifying client");
            expect(SSLException.class, () -> request(trust, bind, port, "mismatch.example",
                    "TLSv1.3", "GET", "/ready", authority, ""), "client verifies advertised identity");
            check(request(trust, bind, port, DNS, "TLSv1.3", "GET", "/ready", authority, "").status() == 200,
                    "verifying client supports certificate DNS SAN");
            check(request(trust, bind, port, bind, "TLSv1.3", "GET", "/ready", "wrong.example", "").status() == 403,
                    "HTTPS rejects unexpected Host");
            check(request(trust, bind, port, bind, "TLSv1.3", "GET", "/ready", authority,
                    "Origin: https://wrong.example\r\n").status() == 403, "HTTPS rejects unexpected Origin");
            check(request(trust, bind, port, bind, "TLSv1.3", "GET", "/ready", authority,
                    "Origin: https://" + authority + "\r\n").status() == 200, "HTTPS accepts exact Origin");
            for (String method : List.of("POST", "HEAD", "PUT", "DELETE", "OPTIONS")) {
                Response response = request(trust, bind, port, bind, "TLSv1.3", method, "/ready", authority, "");
                check(response.status() == 405 && response.body().isEmpty()
                        && response.headers().toLowerCase(java.util.Locale.ROOT).contains("allow: get"),
                        "unsupported readiness method " + method);
            }
            for (String path : List.of("/", "/ready/", "/ready?detail=1", "/health", "/search?q=fixture", "/categories",
                    "/document/view?name=" + FILE, "/document/text?name=" + FILE, "/document/download?name=" + FILE,
                    "/admin/documents", "/admin/organization", "/login", "/logout", "/session")) {
                Response response = request(trust, bind, port, bind, "TLSv1.3", "GET", path, authority, "");
                check(response.status() == 404 && response.body().isEmpty(), "isolated HTTPS route " + path);
            }
            workerBounds(listener);
        } finally {
            listener.stop();
            listener.awaitTermination();
        }
        check(listener.workers().isTerminated(), "HTTPS workers terminate on close");
        checkFree(transport.socket(), "standalone HTTPS port is released");
    }

    private static void workerBounds(SearchServer.Listener listener) throws Exception {
        var release = new CountDownLatch(1);
        var entered = new CountDownLatch(4);
        try {
            for (int i = 0; i < 4; i++) {
                listener.workers().execute(() -> {
                    entered.countDown();
                    try { release.await(); }
                    catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                });
            }
            check(entered.await(5, TimeUnit.SECONDS), "bounded HTTPS workers reached four busy threads");
            for (int i = 0; i < 64; i++) { listener.workers().execute(() -> {}); }
            check(listener.workers().getPoolSize() == 4 && listener.workers().getQueue().size() == 64,
                    "HTTPS executor stays within four workers and 64 queued tasks");
            expect(RejectedExecutionException.class, () -> listener.workers().execute(() -> {}),
                    "HTTPS executor rejects work when full");
        } finally {
            release.countDown();
        }
    }

    private static void lifecycle(Path root, String bind, Credentials credentials, SSLContext trust) throws Exception {
        Path installation = Files.createDirectory(root.resolve("installation"));
        Path web = Files.createDirectory(installation.resolve("web"));
        try (var assets = Files.list(Path.of("web"))) {
            for (Path asset : assets.filter(Files::isRegularFile).toList()) {
                Files.copy(asset, web.resolve(asset.getFileName()));
            }
        }
        Path collection = Files.createDirectories(installation.resolve("data/lan-demo"));
        Files.writeString(collection.resolve(FILE), CONTENT);
        try (ServerSocket occupiedHttps = listening(new InetSocketAddress(bind, 0))) {
            int port = occupiedHttps.getLocalPort();
            int lan = freePort(bind);
            var config = configuration(bind, port, bind, credentials);
            Path log = installation.resolve("child.log");
            Process failure = child(installation, log, config, List.of("rollback", bind, Integer.toString(lan)));
            check(finish(failure) == 0 && Files.readString(log).contains("Rollback verified"),
                    "HTTPS bind collision releases loopback, LAN and managed collection in the same JVM");
            checkFree(LOCAL, "loopback port released after failed startup");
            checkFree(new InetSocketAddress(bind, lan), "LAN port released after failed HTTPS bind");
        }
        int port = freePort(bind);
        int lan;
        try (ServerSocket reserve = listening(new InetSocketAddress(bind, port))) {
            lan = freePort(bind);
        }
        var config = configuration(bind, port, bind, credentials);
        Path log = installation.resolve("child.log");
        var missing = changed(config, "IIT_HTTPS_KEYSTORE", root.resolve("missing.p12").toString());
        Process invalid = child(installation, log, missing, List.of("invalid", bind, Integer.toString(lan)));
        check(finish(invalid) == 0 && Files.readString(log).contains("Certificate startup refusal verified"),
                "invalid certificate refuses startup before opening HTTP listeners");

        Process running = child(installation, log, config, List.of("serve", bind, Integer.toString(lan)));
        try {
            awaitReady(running, log);
            Response ready = request(trust, bind, port, bind, "TLSv1.3", "GET", "/ready", bind + ":" + port, "");
            check(ready.status() == 200 && ready.body().equals("OK\n"), "SearchServer owns working HTTPS readiness");
            Response document = request(null, bind, lan, bind, null, "GET",
                    "/document/text?name=" + FILE, bind + ":" + lan, "");
            check(document.status() == 200 && document.body().equals(CONTENT), "existing LAN HTTP fixture remains usable");
            Response isolated = request(trust, bind, port, bind, "TLSv1.3", "GET",
                    "/document/text?name=" + FILE, bind + ":" + port, "");
            check(isolated.status() == 404 && isolated.body().isEmpty(), "active collection bytes cannot cross into HTTPS");
            check(request(null, bind, lan, bind, null, "GET", "/ready", bind + ":" + lan, "").status() == 404,
                    "HTTP requests are not redirected to HTTPS");
            check(request(null, "127.0.0.1", 8080, "127.0.0.1", null, "GET", "/admin/documents",
                    "127.0.0.1:8080", "").status() == 401, "existing loopback administrator bearer check remains active");
            check(request(null, bind, lan, bind, null, "GET", "/admin/documents", bind + ":" + lan, "").status() == 404,
                    "plain LAN administration stays isolated");
        } finally {
            check(finish(running) == 0 && Files.readString(log).contains("Fixture server closed"),
                    "owned SearchServer finishes graceful shutdown");
        }
        checkFree(LOCAL, "loopback port released after graceful shutdown");
        checkFree(new InetSocketAddress(bind, lan), "LAN port released after graceful shutdown");
        checkFree(new InetSocketAddress(bind, port), "HTTPS port released after graceful shutdown");
    }

    private static void runChild(String[] args) throws Exception {
        String[] options = {"--managed-lan", args[1], args[2]};
        if ("serve".equals(args[0])) {
            try (var server = SearchServer.start(options)) {
                System.out.println("Fixture server ready");
                System.in.read();
            }
            System.out.println("Fixture server closed");
        } else if ("rollback".equals(args[0])) {
            expect(BindException.class, () -> startUnexpected(options), "HTTPS bind must fail");
            checkFree(LOCAL, "rollback releases loopback in-process");
            checkFree(new InetSocketAddress(args[1], Integer.parseInt(args[2])), "rollback releases LAN in-process");
            try (var store = DocumentStore.openWithOcr(Path.of("data/lan-demo"), null, null)) {
                check(store.getSearchEngine().getDocumentCount() == 1, "managed collection reopens after rollback");
            }
            System.out.println("Rollback verified");
        } else if ("invalid".equals(args[0])) {
            expect(HttpsTransport.ConfigurationException.class, () -> startUnexpected(options), "invalid certificate refuses startup");
            checkFree(LOCAL, "invalid certificate leaves loopback free");
            checkFree(new InetSocketAddress(args[1], Integer.parseInt(args[2])), "invalid certificate leaves LAN port free");
            System.out.println("Certificate startup refusal verified");
        } else {
            throw new IllegalArgumentException("Unexpected test mode.");
        }
    }

    private static void startUnexpected(String[] options) throws IOException {
        try (var server = SearchServer.start(options)) {
            throw new AssertionError("SearchServer unexpectedly started.");
        }
    }

    private static Process child(Path directory, Path log, Map<String, String> config, List<String> args) throws IOException {
        String separator = System.getProperty("path.separator");
        String classpath = Arrays.stream(System.getProperty("java.class.path").split(Pattern.quote(separator)))
                .map(entry -> Path.of(entry).toAbsolutePath().toString()).collect(Collectors.joining(separator));
        var command = new ArrayList<>(List.of(tool("java"), "-cp", classpath, HttpsTransportTests.class.getName()));
        command.addAll(args);
        ProcessBuilder builder = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true)
                .redirectOutput(log.toFile());
        builder.environment().keySet().removeIf(name -> name.startsWith("IIT_"));
        builder.environment().putAll(config);
        builder.environment().put("IIT_SEARCH_ADMIN_TOKEN", UUID.randomUUID().toString());
        return builder.start();
    }

    private static int finish(Process process) throws Exception {
        process.getOutputStream().close();
        if (!process.waitFor(15, TimeUnit.SECONDS)) {
            process.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
            throw new AssertionError("Owned test process did not exit.");
        }
        return process.exitValue();
    }

    private static void awaitReady(Process process, Path log) throws Exception {
        for (int i = 0; i < 100 && process.isAlive(); i++) {
            if (Files.readString(log).contains("Fixture server ready")) { return; }
            Thread.sleep(75);
        }
        throw new AssertionError("Owned SearchServer did not become ready. " + Files.readString(log));
    }

    record Response(int status, String headers, String body, String protocol) {}

    static Response request(SSLContext context, String bind, int port, String serverName, String protocol,
                                    String method, String path, String authority, String headers) throws IOException {
        return request(context, bind, port, serverName, protocol, method, path, authority, headers, null);
    }

    static Response request(SSLContext context, String bind, int port, String serverName, String protocol,
                            String method, String path, String authority, String headers, String body) throws IOException {
        try (Socket connection = new Socket()) {
            connection.connect(new InetSocketAddress(bind, port), 2500);
            connection.setSoTimeout(2500);
            if (context == null) { return exchange(connection, method, path, authority, headers, "HTTP", body); }
            try (SSLSocket socket = (SSLSocket) context.getSocketFactory().createSocket(connection, serverName, port, true)) {
                SSLParameters params = socket.getSSLParameters();
                params.setEndpointIdentificationAlgorithm("HTTPS");
                params.setProtocols(new String[]{protocol});
                socket.setSSLParameters(params);
                socket.startHandshake();
                return exchange(socket, method, path, authority, headers, socket.getSession().getProtocol(), body);
            }
        }
    }

    private static Response exchange(Socket socket, String method, String path, String authority, String headers,
                                     String protocol, String body) throws IOException {
        byte[] payload = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
        String message = method + " " + path + " HTTP/1.1\r\nHost: " + authority + "\r\n"
                + "Connection: close\r\n" + headers
                + (body == null ? "" : "Content-Length: " + payload.length + "\r\n") + "\r\n";
        socket.getOutputStream().write(message.getBytes(StandardCharsets.US_ASCII));
        if (payload.length != 0) { socket.getOutputStream().write(payload); }
        String response = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int boundary = response.indexOf("\r\n\r\n");
        if (boundary < 0 || !response.startsWith("HTTP/1.1 ")) { throw new IOException("No complete HTTP response."); }
        return new Response(Integer.parseInt(response.substring(9, 12)), response.substring(0, boundary),
                response.substring(boundary + 4), protocol);
    }

    record Credentials(Path store, Path password) {}

    static Map<String, String> configuration(String bind, int port, String host, Credentials credentials) {
        return Map.of("IIT_HTTPS_BIND", bind, "IIT_HTTPS_PORT", Integer.toString(port), "IIT_HTTPS_HOST", host,
                "IIT_HTTPS_KEYSTORE", credentials.store().toString(), "IIT_HTTPS_PASSWORD_FILE", credentials.password().toString());
    }

    private static Map<String, String> changed(Map<String, String> source, String name, String value) {
        var copy = new HashMap<>(source);
        copy.put(name, value);
        return copy;
    }

    static Path signedIdentity(Path root, Path password, String bind) throws Exception {
        Path issuer = root.resolve("issuer.p12");
        keytool(issuer, password, "-genkeypair", "-alias", "issuer", "-keyalg", "EC", "-groupname", "secp256r1",
                "-dname", "CN=Temporary IIT Transport CA", "-validity", "7",
                "-ext", "bc:c=ca:true", "-ext", "ku:c=keyCertSign,cRLSign");
        Path leaf = root.resolve("leaf.p12");
        String san = "san=ip:" + bind + ",dns:" + DNS;
        keytool(leaf, password, "-genkeypair", "-alias", "leaf", "-keyalg", "RSA", "-keysize", "2048",
                "-dname", "CN=" + DNS, "-validity", "7", "-ext", san, "-ext", "eku=serverAuth", "-ext", "ku=digitalSignature");
        Path csr = root.resolve("leaf.csr");
        Path signed = root.resolve("leaf.cer");
        Path authority = root.resolve("issuer.cer");
        keytool(leaf, password, "-certreq", "-alias", "leaf", "-file", csr.toString());
        keytool(issuer, password, "-gencert", "-alias", "issuer", "-infile", csr.toString(), "-outfile", signed.toString(),
                "-validity", "5", "-ext", san, "-ext", "eku=serverAuth", "-ext", "ku=digitalSignature");
        keytool(issuer, password, "-exportcert", "-alias", "issuer", "-file", authority.toString());
        keytool(leaf, password, "-importcert", "-alias", "issuer", "-file", authority.toString(), "-noprompt");
        keytool(leaf, password, "-importcert", "-alias", "leaf", "-file", signed.toString(), "-noprompt");
        return leaf;
    }

    private static Path variant(Path root, Path password, String fixture, String bind, String... extensions) throws Exception {
        Path store = root.resolve(fixture + ".p12");
        var args = new ArrayList<>(List.of("-genkeypair", "-alias", "leaf", "-keyalg", "EC", "-groupname", "secp256r1",
                "-dname", "CN=" + bind, "-validity", "1"));
        for (String extension : extensions) { args.addAll(List.of("-ext", extension)); }
        keytool(store, password, args.toArray(String[]::new));
        return store;
    }

    private static void expiredVariant(Path root, Map<String, String> valid, Path password,
                                       String bind, String name, String time) throws Exception {
        Path store = root.resolve(name + ".p12");
        keytool(store, password, "-genkeypair", "-alias", "leaf", "-keyalg", "EC", "-groupname", "secp256r1",
                "-dname", "CN=" + bind, "-startdate", time, "-validity", "1",
                "-ext", "san=ip:" + bind, "-ext", "eku=serverAuth", "-ext", "ku=digitalSignature");
        expectConfig(changed(valid, "IIT_HTTPS_KEYSTORE", store.toString()), name + " certificate");
    }

    private static void keytool(Path store, Path password, String... args) throws Exception {
        var command = new ArrayList<>(List.of(tool("keytool")));
        command.addAll(List.of(args));
        command.addAll(List.of("-storetype", "PKCS12", "-keystore", store.toString(), "-storepass:file", password.toString()));
        Process process = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        if (finish(process) != 0) { throw new AssertionError("Temporary certificate generation failed at " + args[0]); }
        ownerOnly(store);
    }

    static SSLContext trust(Path file, Path password, String alias) throws Exception {
        char[] pass = Files.readString(password).stripTrailing().toCharArray();
        Certificate certificate;
        try {
            certificate = load(file, pass).getCertificate(alias);
        } finally {
            Arrays.fill(pass, '\0');
        }
        KeyStore trusted = KeyStore.getInstance("PKCS12");
        trusted.load(null, null);
        trusted.setCertificateEntry("test-ca", certificate);
        TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(trusted);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, trust.getTrustManagers(), null);
        return context;
    }

    private static KeyStore load(Path file, char[] password) throws Exception {
        return KeyStore.getInstance(file.toFile(), password);
    }

    private static void save(KeyStore store, Path file, char[] password) throws Exception {
        try (var output = Files.newOutputStream(file)) { store.store(output, password); }
        ownerOnly(file);
    }

    static Path secret(Path file, String value) throws IOException {
        writeSecret(file, value.getBytes(StandardCharsets.UTF_8));
        return file;
    }

    private static void writeSecret(Path file, byte[] contents) throws IOException {
        Files.write(file, contents);
        ownerOnly(file);
    }

    private static void ownerOnly(Path file) throws IOException {
        if (Files.getFileStore(file).supportsFileAttributeView("posix")) {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        }
    }

    static String testAddress() throws IOException {
        String configured = System.getenv("IIT_LAN_TEST_ADDRESS");
        if (configured != null) { return LanAccess.bindPrivate(configured, 443).socket().getAddress().getHostAddress(); }
        for (NetworkInterface adapter : NetworkInterface.networkInterfaces().toList()) {
            if (!adapter.isUp() || adapter.isLoopback()) { continue; }
            for (var entry : adapter.getInterfaceAddresses()) {
                if (entry.getAddress() instanceof Inet4Address ip && ip.isSiteLocalAddress()
                        && entry.getNetworkPrefixLength() >= 1 && entry.getNetworkPrefixLength() <= 30) {
                    return ip.getHostAddress();
                }
            }
        }
        throw new IOException("The HTTPS suite requires an active private IPv4 interface.");
    }

    private static String tool(String name) {
        return Path.of(System.getProperty("java.home"), "bin", name).toString();
    }

    static int freePort(String bind) throws IOException {
        try (ServerSocket socket = listening(new InetSocketAddress(bind, 0))) {
            return socket.getLocalPort();
        }
    }

    static ServerSocket listening(InetSocketAddress address) throws IOException {
        var socket = new ServerSocket();
        try {
            socket.bind(address);
            return socket;
        } catch (IOException failure) {
            socket.close();
            throw failure;
        }
    }

    private static void checkFree(InetSocketAddress address, String description) throws IOException {
        try (ServerSocket probe = listening(address)) { check(probe.isBound(), description); }
    }

    private static void expectConfig(Map<String, String> config, String description) throws Exception {
        expect(HttpsTransport.ConfigurationException.class, () -> HttpsTransport.configure(config), description);
    }

    private static void expect(Class<? extends Exception> expected, CheckedRunnable action, String description)
            throws Exception {
        try {
            action.run();
            throw new AssertionError(description + " unexpectedly succeeded.");
        } catch (Exception failure) {
            check(expected.isInstance(failure), description + " produced " + failure.getClass().getSimpleName());
        }
    }

    private static void check(boolean condition, String description) {
        if (!condition) { throw new AssertionError(description); }
        passed++;
    }

    @FunctionalInterface
    private interface CheckedRunnable { void run() throws Exception; }

    private static final class CapturedParameters extends HttpsParameters {
        private final HttpsConfigurator configurator;
        private SSLParameters policy;

        CapturedParameters(HttpsConfigurator configurator) { this.configurator = configurator; }
        @Override public HttpsConfigurator getHttpsConfigurator() { return configurator; }
        @Override public InetSocketAddress getClientAddress() { return LOCAL; }
        @Override public void setSSLParameters(SSLParameters supplied) { policy = supplied; }
    }
}
