import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import auth.AccountStore;
import auth.AccountManagementService;
import auth.AuthenticationService;
import auth.PasswordHasher;
import auth.SessionService;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public class SearchServer {
    private static final String USAGE = "Usage: SearchServer [--phrase-demo | --showcase | --managed | --managed-mixed | --managed-bijoy-doc]";

    private static final String LAN_USAGE = "LAN usage: SearchServer --managed-lan <private-ipv4> <port>";
    private static final InetSocketAddress LOCAL = new InetSocketAddress("127.0.0.1", 8080);

    public static void main(String[] args) {
        try { start(args); }
        catch (IOException | RuntimeException failure) {
            // Startup diagnostics must not disclose tokens or storage paths.
            System.err.println("Server startup failed. Check arguments, managed token/storage, web assets and listener ports.");
            System.err.println(USAGE);
            System.err.println(LAN_USAGE);
            if (failure instanceof OrganizationManifest.RecoveryException recovery) {
                System.err.println(recovery.getMessage());
            }
            if (failure instanceof AccountStorageStartupException) {
                System.err.println("Account storage validation failed. Follow the account backup and recovery guide.");
            }
            if (failure instanceof HttpsTransport.ConfigurationException) {
                System.err.println(failure.getMessage());
            }
            if (failure instanceof DocumentExtractionException extraction
                    && extraction.reason().name().startsWith("OCR_")) {
                System.err.println(extraction.getMessage());
            }
            System.exit(1);
        }
    }

    // Package access also permits owned integration tests to close the actual server.
    static RunningServer start(String[] args) throws IOException {
        return start(args, null);
    }

    static RunningServer start(String[] args, DocumentOcr testExtraction) throws IOException {
        return start(args, testExtraction, Clock.systemUTC(), SessionService.Policy.DEFAULT);
    }

    static RunningServer start(String[] args, DocumentOcr testExtraction, Clock clock,
                               SessionService.Policy sessionPolicy) throws IOException {
        LanAccess lan = null;
        boolean bijoyDoc = args.length == 1 && "--managed-bijoy-doc".equals(args[0]);
        String collection;
        if (args.length == 0) {
            collection = "data";
        } else if (args.length == 1 && "--phrase-demo".equals(args[0])) {
            collection = "data/phrase_samples";
        } else if (args.length == 1 && "--showcase".equals(args[0])) {
            collection = "data/showcase";
        } else if (args.length == 1 && "--managed".equals(args[0])) {
            collection = "data/managed";
        } else if (args.length == 1 && "--managed-mixed".equals(args[0])) {
            collection = "data/managed-mixed";
        } else if (bijoyDoc) {
            collection = "data/managed-bijoy-doc";
        } else if (args.length == 3 && "--managed-lan".equals(args[0])) {
            lan = LanAccess.configure(args[1], args[2]);
            collection = "data/lan-demo";
        } else {
            throw new IllegalArgumentException(USAGE);
        }
        HttpsTransport transport = HttpsTransport.configure(System.getenv());
        boolean mixed = bijoyDoc || lan != null || "data/managed-mixed".equals(collection);
        boolean managed = mixed || "data/managed".equals(collection);
        boolean authenticated = transport != null && transport.authenticated();
        if (authenticated && (!managed || lan != null)) {
            throw new IllegalArgumentException("Authenticated HTTPS requires a managed mode without legacy LAN HTTP.");
        }
        String token = managed && !authenticated ? System.getenv("IIT_SEARCH_ADMIN_TOKEN") : null;
        AccountStore accounts = null;
        if (managed) {
            if (!authenticated) { AdminDocumentHandler.validateToken(token); }
            try {
                if (authenticated) { accounts = AccountStore.open(Path.of(".")); }
                else { AccountStore.validateIfPresent(Path.of(".")); }
            } catch (IOException invalidStorage) {
                throw new AccountStorageStartupException(invalidStorage);
            }
        }
        // JDK 25 HTTP-server limits: close rejected bodies without draining them,
        // and prevent stalled clients from retaining workers indefinitely.
        System.setProperty("sun.net.httpserver.drainAmount", "0");
        System.setProperty("sun.net.httpserver.maxReqTime", "15");
        System.setProperty("sun.net.httpserver.maxRspTime", "30");
        DocumentStore store = null;
        LegacyDocAdapter worker = null;
        OcrService ocr = null;
        AdminDocumentHandler admin = null;
        Listener local = null;
        Listener reader = null;
        Listener https = null;
        var accepting = new AtomicBoolean();
        try {
            // Run from the repository root so data and the fixed web files resolve correctly.
            SearchEngine engine;
            if (mixed && testExtraction == null) {
                ocr = OcrService.configured(System.getenv());
                if (ocr != null) { ocr.probe(); }
            }
            DocumentOcr extraction = testExtraction == null ? ocr : testExtraction;
            if (managed) {
                if (bijoyDoc) {
                    worker = new LegacyDocAdapter(Path.of(System.getenv("IIT_DOC_WORKER_INSTALL")),
                            Path.of(System.getenv("IIT_DOC_WORKER_STAGING")),
                            Path.of(System.getenv("IIT_DOC_WORKER_JAVA")),
                            Long.parseLong(System.getenv("IIT_DOC_WORKER_JAVA_SIZE")),
                            System.getenv("IIT_DOC_WORKER_JAVA_SHA256"), System.getenv("IIT_DOC_WORKER_MANIFEST_SHA256"));
                }
                Path path = Path.of(collection);
                store = authenticated ? DocumentStore.openAuthenticated(path, mixed, worker, extraction)
                        : mixed ? DocumentStore.openWithOcr(path, worker, extraction) : new DocumentStore(path);
                engine = store.getSearchEngine();
            } else {
                engine = new SearchEngine();
                engine.buildIndex(collection);
            }
            System.out.println("Collection: " + collection);
            System.out.println("Indexed " + engine.getDocumentCount() + " documents.");
            String collectionMode = switch (collection) {
                case "data/lan-demo" -> "lan-admin";
                case "data/managed-mixed" -> "managed-mixed";
                case "data/managed-bijoy-doc" -> "managed-bijoy-doc";
                case "data/managed" -> "managed";
                case "data/phrase_samples" -> "phrase-demo";
                case "data/showcase" -> "showcase";
                default -> "default";
            };
            if (extraction != null && mixed) { collectionMode += "-ocr"; }
            Map<String, BrowserAsset> assets = loadBrowserAssets(store, collectionMode);
            Map<String, BrowserAsset> readerAssets = lan == null ? null : loadBrowserAssets(null, "lan-read");
            if (!authenticated) {
                local = Listener.prepare(HttpServer.create());
                serveReads(local.server(), engine, assets, null, accepting);
            }
            if (lan != null) {
                reader = Listener.prepare(HttpServer.create());
                serveReads(reader.server(), engine, readerAssets, lan, accepting);
            }
            if (store != null) {
                admin = authenticated ? AdminDocumentHandler.forHttps(store, worker)
                        : new AdminDocumentHandler(store, token, worker);
                if (local != null) { local.server().createContext("/admin/", whenAccepting(accepting, admin)); }
            }
            if (transport != null) {
                if (authenticated) {
                    var sessions = new SessionService(accounts, clock, sessionPolicy);
                    var passwords = new PasswordHasher();
                    var auth = new AuthenticationService(sessions, passwords, clock, AuthenticationService.AttemptPolicy.DEFAULT);
                    var management = new AccountManagementService(sessions, passwords);
                    var httpsAssets = authenticatedAssets(assets, collectionMode);
                    var gate = new AuthorizationHttp(transport, auth, sessions, management, clock, store,
                            (exchange, view, readerView, check) -> read(exchange, SearchEngine.captured(view),
                                    httpsAssets, null, readerView, check), admin);
                    https = Listener.prepare(transport.prepare(accepting::get, gate));
                } else {
                    https = Listener.prepare(transport.prepare(accepting::get));
                }
            }
            // Start each bound dispatcher so rollback releases its socket on Windows.
            // Handlers stay closed until every requested listener has started.
            if (local != null) { local.start(LOCAL); }
            if (reader != null) { reader.start(lan.socket()); }
            if (https != null) { https.start(transport.socket()); }
            RunningServer running = new RunningServer(local, reader, https, accepting, store, worker, admin, ocr);
            running.installShutdownHook();
            accepting.set(true);
            if (local != null) { System.out.println("Listening on http://127.0.0.1:8080"); }
            if (lan != null) { System.out.println("LAN read-only listener on " + lan.origin()); }
            if (transport != null) { System.out.println("HTTPS readiness on " + transport.origin() + "/ready"); }
            return running;
        } catch (IOException | RuntimeException | Error failure) {
            accepting.set(false);
            if (https != null) { https.abort(); }
            if (reader != null) { reader.abort(); }
            if (local != null) { local.abort(); }
            if (ocr != null) { ocr.close(); }
            boolean adminClosed = true;
            if (admin != null) {
                try { admin.close(); }
                catch (IOException cleanup) { adminClosed = false; failure.addSuppressed(cleanup); }
            }
            if (adminClosed && store != null) {
                try { store.close(); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            }
            if (adminClosed && worker != null) {
                try { worker.close(); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            }
            throw failure;
        }
    }

    private static final class AccountStorageStartupException extends IOException {
        AccountStorageStartupException(IOException cause) {
            super(cause);
        }
    }

    private static HttpHandler whenAccepting(AtomicBoolean accepting, HttpHandler handler) {
        return exchange -> {
            if (accepting.get()) {
                handler.handle(exchange);
            } else {
                try (exchange) { exchange.sendResponseHeaders(503, -1); }
            }
        };
    }

    private static void serveReads(HttpServer server, SearchEngine engine,
                                   Map<String, BrowserAsset> assets, LanAccess lan, AtomicBoolean accepting) {
        server.createContext("/", whenAccepting(accepting, exchange ->
                read(exchange, SearchEngine.captured(engine.snapshot()), assets, lan, false, () -> true)));
    }

    @FunctionalInterface
    interface ResponseCheck { boolean allowed() throws IOException; }

    private static void read(HttpExchange exchange, SearchEngine engine, Map<String, BrowserAsset> assets,
                             LanAccess lan, boolean readerView, ResponseCheck check) throws IOException {
        try (exchange) {
            if (lan != null && !lan.allows(exchange)) {
                exchange.sendResponseHeaders(403, -1);
                return;
            }
            String path = exchange.getRequestURI().getRawPath();
            boolean documentRoute = "/document/view".equals(path) || "/document/download".equals(path)
                    || "/document/text".equals(path);
            BrowserAsset asset = assets.get(path);
            if (asset == null && !"/health".equals(path) && !"/search".equals(path)
                    && !"/categories".equals(path) && !documentRoute) {
                exchange.sendResponseHeaders(404, -1);
            } else if (!"GET".equals(exchange.getRequestMethod())) {
                exchange.getResponseHeaders().set("Allow", "GET");
                exchange.sendResponseHeaders(405, -1);
            } else if (asset != null) {
                if (path.startsWith("/admin.")) {
                    exchange.getResponseHeaders().set("Cache-Control", "no-store");
                    exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
                    if (!exchange.getResponseHeaders().containsKey("Content-Security-Policy")) {
                        exchange.getResponseHeaders().set("Content-Security-Policy", "default-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'");
                    }
                }
                String text = readerView && ("/search.html".equals(path) || "/reader.html".equals(path))
                        ? asset.content().replace("<body ", "<body data-reader-view=\"true\" ") : asset.content();
                if (check.allowed()) { sendResponse(exchange, 200, text, asset.mediaType()); }
            } else if ("/health".equals(path)) {
                sendText(exchange, 200, "OK");
            } else if ("/categories".equals(path)) {
                exchange.getResponseHeaders().set("Cache-Control", "no-store");
                var snapshot = engine.snapshot();
                String categories = readerView ? OrganizationHttp.readerCategories(snapshot)
                        : OrganizationHttp.categories(snapshot.organization());
                if (check.allowed()) { sendJson(exchange, 200, "{\"categories\":" + categories + "}"); }
            } else if (documentRoute) {
                sendDocument(exchange, engine, path, check);
            } else {
                int status = 200;
                String json;
                try { json = searchResponse(engine, parseQuery(exchange.getRequestURI().getRawQuery())); }
                catch (IllegalArgumentException invalidQuery) {
                    status = 400;
                    json = "{\"error\":" + jsonString("Bad request: " + invalidQuery.getMessage()) + "}";
                }
                if (check.allowed()) { sendJson(exchange, status, json); }
            }
        }
    }

    private static String searchResponse(SearchEngine engine, SearchRequest request) {
        return switch (request.mode()) {
            case "phrase" -> documentJson(request.query(), request.mode(), engine.searchPhrase(request.query(), request.category()));
            case "boolean" -> documentJson(request.query(), request.mode(), engine.searchBoolean(request.query(), request.category()));
            default -> request.classicalMode() != null ? classicalJson(request,
                    engine.searchClassical(request.query(), request.classicalMode(), request.k(), request.category()).hits())
                    : searchJson(request.query(), request.k() == null ? engine.search(request.query(), request.category())
                            : engine.searchTopK(request.query(), request.k(), request.category()));
        };
    }

    private record BrowserAsset(String content, String mediaType) { }

    private static Map<String, BrowserAsset> authenticatedAssets(Map<String, BrowserAsset> legacy, String mode)
            throws IOException {
        var assets = new HashMap<>(legacy);
        assets.put("/search.html", sessionPage(assets.get("/")));
        var reader = sessionPage(assets.get("/reader.html"));
        assets.put("/reader.html", new BrowserAsset(reader.content()
                .replace("href=\"/\" class=\"back-link\"", "href=\"/search.html\" class=\"back-link\""), reader.mediaType()));
        var manager = sessionPage(assets.get("/admin.html"));
        assets.put("/admin.html", new BrowserAsset(manager.content().replace("id=\"access-panel\"", "id=\"access-panel\" hidden"),
                manager.mediaType()));
        loadBrowserAsset(assets, "signin.html", "/", mode);
        loadBrowserAsset(assets, "auth.js", "/auth.js", mode);
        return Map.copyOf(assets);
    }

    private static BrowserAsset sessionPage(BrowserAsset asset) {
        return new BrowserAsset(asset.content()
                .replaceFirst("(?m)^    <script", "    <script src=\"/auth.js\" defer></script>\n    <script")
                .replace("<body", "<body data-https-auth=\"true\""), asset.mediaType());
    }

    private static Map<String, BrowserAsset> loadBrowserAssets(DocumentStore store, String mode) throws IOException {
        Map<String, BrowserAsset> assets = new HashMap<>();
        loadBrowserAsset(assets, "index.html", "/", mode);
        for (String file : List.of("app.js", "styles.css", "ui.js", "reader.html", "reader.js", "highlight.js", "document-ui.js")) {
            loadBrowserAsset(assets, file, "/" + file, mode);
        }
        if (store != null) {
            for (String file : List.of("admin.html", "admin.js", "admin.css")) {
                loadBrowserAsset(assets, file, "/" + file, mode);
            }
            BrowserAsset admin = assets.get("/admin.html");
            String limits = java.util.stream.Stream.of(DocumentFormat.TXT, DocumentFormat.PDF,
                    DocumentFormat.DOCX, DocumentFormat.DOC)
                    .map(format -> Integer.toString(store.maxDocumentBytes(format)))
                    .collect(java.util.stream.Collectors.joining(","));
            if (mode.endsWith("-ocr")) {
                limits += "," + store.maxDocumentBytes(DocumentFormat.PNG) + "," + store.maxDocumentBytes(DocumentFormat.JPEG);
            }
            assets.put("/admin.html", new BrowserAsset(
                    admin.content().replace("data-upload-limits=\"\"", "data-upload-limits=\"" + limits + "\""),
                    admin.mediaType()));
        }
        return Map.copyOf(assets);
    }

    private static void loadBrowserAsset(Map<String, BrowserAsset> assets, String file, String path, String mode) throws IOException {
        String mediaType = file.endsWith(".html") ? "text/html"
                : file.endsWith(".css") ? "text/css" : "text/javascript";
        String content = Files.readString(Path.of("web", file), StandardCharsets.UTF_8);
        if (file.equals("index.html") || file.equals("admin.html")) {
            content = content.replace("data-collection-mode=\"unconfigured\"", "data-collection-mode=\"" + mode + "\"");
        }
        assets.put(path, new BrowserAsset(content, mediaType + "; charset=utf-8"));
    }

    private static void sendDocument(HttpExchange exchange, SearchEngine engine, String path, ResponseCheck check) throws IOException {
        String name;
        try { name = parseDocumentName(exchange.getRequestURI().getRawQuery()); }
        catch (IllegalArgumentException invalidName) {
            if (check.allowed()) { sendJson(exchange, 400, "{\"error\":\"Bad request: Invalid document name.\"}"); }
            return;
        }
        IndexedContent content = engine.findIndexedContent(name);
        if (content == null) {
            if (check.allowed()) { sendJson(exchange, 404, "{\"error\":\"Document not found.\"}"); }
            return;
        }
        boolean text = "/document/text".equals(path);
        boolean download = "/document/download".equals(path);
        if (!text && !download && content.format() != DocumentFormat.TXT) {
            if (check.allowed()) { sendJson(exchange, 415, "{\"error\":\"Use /document/text or /document/download for this format.\"}"); }
            return;
        }
        byte[] body = text ? content.extractedText().getBytes(StandardCharsets.UTF_8) : content.copyOriginalBytes();
        if (!check.allowed()) { return; }
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        if (text) {
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.getResponseHeaders().set("X-Extraction-Source", content.source().wireName());
        } else if (download) {
            exchange.getResponseHeaders().set("Content-Disposition", attachmentFilename(content.document().getFilename()));
        }
        sendBytes(exchange, body, text ? DocumentFormat.TXT.originalMediaType() : content.format().originalMediaType());
    }

    record Listener(HttpServer server, ThreadPoolExecutor workers) {
        static Listener prepare(HttpServer server) {
            ThreadPoolExecutor workers = new ThreadPoolExecutor(4, 4, 0, TimeUnit.MILLISECONDS,
                    new ArrayBlockingQueue<>(64), new ThreadPoolExecutor.AbortPolicy());
            server.setExecutor(workers);
            return new Listener(server, workers);
        }

        void start(InetSocketAddress address) throws IOException {
            server.bind(address, 64);
            server.start();
        }

        void abort() {
            server.stop(0);
            workers.shutdownNow();
        }

        void stop() {
            server.stop(1);
            workers.shutdown();
        }

        void awaitTermination() throws InterruptedException {
            if (!workers.awaitTermination(5, TimeUnit.SECONDS)) { workers.shutdownNow(); }
        }
    }

    static final class RunningServer implements AutoCloseable {
        private final Listener local;
        private final Listener reader;
        private final Listener https;
        private final AtomicBoolean accepting;
        private final DocumentStore store;
        private final LegacyDocAdapter worker;
        private final AdminDocumentHandler admin;
        private final OcrService ocr;
        private final AtomicBoolean closed = new AtomicBoolean();
        private Thread shutdownHook;

        private RunningServer(Listener local, Listener reader, Listener https, AtomicBoolean accepting,
                              DocumentStore store, LegacyDocAdapter worker, AdminDocumentHandler admin, OcrService ocr) {
            this.local = local;
            this.reader = reader;
            this.https = https;
            this.accepting = accepting;
            this.store = store;
            this.worker = worker;
            this.admin = admin;
            this.ocr = ocr;
        }

        private void installShutdownHook() {
            shutdownHook = new Thread(() -> {
                try { close(); } catch (IOException failure) { System.err.println("Managed storage shutdown failed."); }
            }, "search-server-shutdown");
            Runtime.getRuntime().addShutdownHook(shutdownHook);
        }

        public void close() throws IOException {
            if (!closed.compareAndSet(false, true)) { return; }
            accepting.set(false);
            if (https != null) { https.stop(); }
            if (ocr != null) { ocr.close(); }
            if (reader != null) { reader.stop(); }
            if (local != null) { local.stop(); }
            try {
                if (https != null) { https.awaitTermination(); }
                if (reader != null) { reader.awaitTermination(); }
                if (local != null) { local.awaitTermination(); }
            } catch (InterruptedException interrupted) {
                if (https != null) { https.workers().shutdownNow(); }
                if (reader != null) { reader.workers().shutdownNow(); }
                if (local != null) { local.workers().shutdownNow(); }
                Thread.currentThread().interrupt();
            } finally {
                try {
                    if (admin != null) { admin.close(); }
                    try { if (store != null) { store.close(); } }
                    finally { if (worker != null) { worker.close(); } }
                }
                finally {
                    if (shutdownHook != null) {
                        try { Runtime.getRuntime().removeShutdownHook(shutdownHook); }
                        catch (IllegalStateException shuttingDown) { /* Already running shutdown hooks. */ }
                    }
                }
            }
        }
    }

    // A null limit requests the full result set.
    private record SearchRequest(String query, String mode, Integer k, ClassicalRetrieval.Mode classicalMode,
                                 String category) { }

    static String parseDocumentName(String rawQuery) {
        if (rawQuery == null) { throw new IllegalArgumentException(); }
        String name = null;
        for (String parameter : rawQuery.split("&", -1)) {
            int separator = parameter.indexOf('=');
            if (separator < 0 || !"name".equals(decodeParameter(parameter.substring(0, separator))) || name != null) {
                throw new IllegalArgumentException();
            }
            name = decodeParameter(parameter.substring(separator + 1));
        }
        if (name == null || name.isBlank() || ".".equals(name) || "..".equals(name)) {
            throw new IllegalArgumentException();
        }
        for (int i = 0; i < name.length(); i++) {
            char character = name.charAt(i);
            if (Character.isISOControl(character) || character == '/' || character == '\\' || character == ':') {
                throw new IllegalArgumentException();
            }
        }
        return name;
    }

    private static String attachmentFilename(String name) {
        StringBuilder fallback = new StringBuilder();
        StringBuilder encoded = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            fallback.append((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || " ._-".indexOf(c) >= 0 ? c : '_');
        }
        // RFC 5987: UTF-8 bytes, percent-encoded; this small unescaped subset is always safe.
        for (byte value : name.getBytes(StandardCharsets.UTF_8)) {
            int c = value & 0xff;
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-') {
                encoded.append((char) c);
            } else {
                encoded.append('%').append(Character.toUpperCase(Character.forDigit(c >> 4, 16)))
                        .append(Character.toUpperCase(Character.forDigit(c & 15, 16)));
            }
        }
        return "attachment; filename=\"" + fallback + "\"; filename*=UTF-8''" + encoded;
    }

    private static SearchRequest parseQuery(String rawQuery) {
        if (rawQuery == null) {
            throw new IllegalArgumentException("Missing q parameter.");
        }
        String query = null;
        String mode = null;
        String kValue = null;
        String category = null;
        // Split before decoding so an encoded '&' remains part of a value.
        for (String parameter : rawQuery.split("&", -1)) {
            int separator = parameter.indexOf('=');
            if (separator < 0) {
                throw new IllegalArgumentException("Parameters must use name=value.");
            }
            String name = decodeParameter(parameter.substring(0, separator));
            String value = decodeParameter(parameter.substring(separator + 1));
            if ("q".equals(name)) {
                if (query != null) {
                    throw new IllegalArgumentException("Duplicate q parameter.");
                }
                query = value;
            } else if ("mode".equals(name)) {
                if (mode != null) {
                    throw new IllegalArgumentException("Duplicate mode parameter.");
                }
                mode = value;
            } else if ("k".equals(name)) {
                if (kValue != null) {
                    throw new IllegalArgumentException("Duplicate k parameter.");
                }
                kValue = value;
            } else if ("category".equals(name)) {
                if (category != null) { throw new IllegalArgumentException("Duplicate category parameter."); }
                category = value;
            }
        }
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("A nonblank q parameter is required.");
        }
        if (mode == null) {
            mode = "keyword";
        }
        ClassicalRetrieval.Mode classical = ClassicalRetrieval.Mode.fromWire(mode);
        if (classical == null && !"keyword".equals(mode) && !"phrase".equals(mode) && !"boolean".equals(mode)) {
            throw new IllegalArgumentException("mode must be keyword or phrase or boolean.");
        }
        Integer k = null;
        if (kValue != null) {
            if (classical == null && !"keyword".equals(mode)) {
                throw new IllegalArgumentException("k is supported only in keyword mode.");
            }
            k = parseK(kValue);
        }
        return new SearchRequest(query, mode, k, classical, "".equals(category) ? null : category);
    }

    private static int parseK(String value) {
        String message = "k must be a decimal integer from 1 to 2147483647.";
        if (value.isEmpty()) {
            throw new IllegalArgumentException(message);
        }
        // Accept ASCII decimal digits only, after the existing URL decoding.
        // parseInt alone would also accept signs and some non-ASCII digits.
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) < '0' || value.charAt(i) > '9') {
                throw new IllegalArgumentException(message);
            }
        }
        try {
            int k = Integer.parseInt(value);
            if (k < 1) {
                throw new IllegalArgumentException(message);
            }
            return k;
        } catch (NumberFormatException outOfRange) {
            throw new IllegalArgumentException(message);
        }
    }

    static String decodeParameter(String encoded) {
        byte[] input = encoded.getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream decoded = new ByteArrayOutputStream();
        for (int i = 0; i < input.length; i++) {
            if (input[i] == '%') {
                if (i + 2 >= input.length) {
                    throw new IllegalArgumentException("Incomplete URL escape.");
                }
                int high = Character.digit((char) input[i + 1], 16);
                int low = Character.digit((char) input[i + 2], 16);
                if (high < 0 || low < 0) {
                    throw new IllegalArgumentException("Invalid URL escape.");
                }
                decoded.write(high * 16 + low);
                i += 2;
            } else {
                decoded.write(input[i] == '+' ? ' ' : input[i]);
            }
        }
        try {
            // Reject invalid UTF-8 instead of silently substituting replacement characters.
            return StandardCharsets.UTF_8.newDecoder()
                    .decode(ByteBuffer.wrap(decoded.toByteArray())).toString();
        } catch (CharacterCodingException invalidEncoding) {
            throw new IllegalArgumentException("Query parameters must use valid UTF-8.");
        }
    }

    private static String searchJson(String query, List<SearchResult> results) {
        StringBuilder response = new StringBuilder("{\"query\":");
        response.append(jsonString(query)).append(",\"results\":[");
        for (int i = 0; i < results.size(); i++) {
            if (i > 0) {
                response.append(',');
            }
            SearchResult result = results.get(i);
            response.append("{\"filename\":")
                    .append(jsonString(result.getDocument().getFilename()))
                    .append(",\"score\":").append(result.getScore()).append('}');
        }
        return response.append("]}").toString();
    }

    private static String classicalJson(SearchRequest request, List<ClassicalRetrieval.Hit> hits) {
        StringBuilder response = new StringBuilder("{\"query\":");
        response.append(jsonString(request.query())).append(",\"mode\":")
                .append(jsonString(request.mode())).append(",\"results\":[");
        for (int i = 0; i < hits.size(); i++) {
            if (i > 0) { response.append(','); }
            var hit = hits.get(i);
            response.append("{\"filename\":").append(jsonString(hit.document().getFilename()))
                    .append(",\"score\":").append(hit.score()).append(",\"matchedTerms\":[");
            for (int t = 0; t < hit.matchedTerms().size(); t++) {
                if (t > 0) { response.append(','); }
                response.append(jsonString(hit.matchedTerms().get(t)));
            }
            response.append("]}");
        }
        return response.append("]}").toString();
    }

    // Phrase and Boolean retrieval both return filenames without ranking scores.
    private static String documentJson(String query, String mode, List<Document> documents) {
        StringBuilder response = new StringBuilder("{\"query\":");
        response.append(jsonString(query)).append(",\"mode\":")
                .append(jsonString(mode)).append(",\"results\":[");
        for (int i = 0; i < documents.size(); i++) {
            if (i > 0) {
                response.append(',');
            }
            response.append("{\"filename\":")
                    .append(jsonString(documents.get(i).getFilename())).append('}');
        }
        return response.append("]}").toString();
    }

    static String jsonString(String value) {
        StringBuilder escaped = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char character = value.charAt(i);
            switch (character) {
                case '"' -> escaped.append("\\\"");
                case '\\' -> escaped.append("\\\\");
                case '\b' -> escaped.append("\\b");
                case '\f' -> escaped.append("\\f");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\t' -> escaped.append("\\t");
                default -> {
                    if (character < 0x20) {
                        escaped.append("\\u00")
                                .append(Character.forDigit(character >> 4, 16))
                                .append(Character.forDigit(character & 0xf, 16));
                    } else {
                        escaped.append(character);
                    }
                }
            }
        }
        return escaped.append('"').toString();
    }

    static void sendJson(HttpExchange exchange, int status, String json) throws IOException {
        sendResponse(exchange, status, json, "application/json; charset=utf-8");
    }

    private static void sendText(HttpExchange exchange, int status, String text) throws IOException {
        sendResponse(exchange, status, text, "text/plain; charset=utf-8");
    }

    static void sendBytes(HttpExchange exchange, byte[] bytes, String contentType) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", contentType);
        // HttpServer uses response length 0 for chunking; -1 correctly represents an empty file.
        if (bytes.length == 0) {
            exchange.sendResponseHeaders(200, -1);
            return;
        }
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    private static void sendResponse(HttpExchange exchange, int status, String text,
                                     String contentType) throws IOException {
        byte[] response = text.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, response.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(response);
        }
    }
}
