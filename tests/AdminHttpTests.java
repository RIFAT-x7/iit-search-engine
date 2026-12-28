import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** Run through RunAdminHttpTests.ps1: all files and servers belong to that runner. */
public class AdminHttpTests {
    private static final String BASE = "http://127.0.0.1:8080";
    private static final String ROUTE = "/admin/documents";
    private static final String TOKEN = System.getenv("IIT_SEARCH_ADMIN_TOKEN");
    private static final Path ROOT = Path.of("data", "managed");
    private static final Path MIXED_ROOT = Path.of("data", "managed-mixed");
    private static final String PDF = "application/pdf";
    private static final String DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
    private static final byte[] ORIGINAL = utf8("\ufeffalpha alpha obsolete old phrase\r\nবাংলা\n");
    private static final HttpClient CLIENT = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private static int passed;
    private static int failed;
    @FunctionalInterface private interface Check { void run() throws Exception; }

    public static void main(String[] args) throws Exception {
        if (!Files.isRegularFile(Path.of(".admin-http-test-owned"))) {
            throw new IllegalStateException("Use the isolated administrative test runner.");
        }
        try (CLIENT) {
            run("Token configuration rejects missing, blank, short and unsafe values", () -> {
                for (String value : new String[] {null, "", " ", "short", "a".repeat(31),
                        "a".repeat(257), "a".repeat(32) + " ", "é".repeat(32)}) {
                    try { AdminDocumentHandler.validateToken(value); throw new AssertionError("Invalid token accepted"); }
                    catch (IllegalArgumentException expected) { }
                }
            });
            run("All demonstration modes keep public reads and reject administration", () -> {
                for (String[] mode : new String[][] {{}, {"--phrase-demo"}, {"--showcase"}}) {
                    try (var server = SearchServer.start(mode)) {
                        status(get("/health"), 200);
                        assertPageMode("/?mode=managed-mixed", "index.html", mode.length == 0 ? "default" : mode[0].substring(2));
                        check(search("alpha", "keyword").statusCode() == 200, "Public search");
                        for (String method : List.of("GET", "POST", "PUT", "DELETE")) {
                            status(request(method, ROUTE + "?name=a.txt", utf8("alpha"), true, "text/plain"), 404);
                        }
                        for (String path : List.of("/admin.html", "/admin.js", "/admin.css")) {
                            status(get(path), 404);
                            status(request("POST", path, null, true, null), 404);
                        }
                    }
                }
                check(!Files.exists(ROOT), "Demo mode opened managed storage");
            });
            managedTests();
            run("Closing and reopening managed mode preserves files and releases locks", () -> {
                try (DocumentStore probe = new DocumentStore(ROOT)) {
                    check(probe.listDocumentNames().equals(List.of("b.txt", "persist.txt", "z.txt")), "Lock or persistent inventory");
                }
                try (var server = SearchServer.start(new String[] {"--managed"})) {
                    check(names(search("persistent", "keyword")).equals(List.of("persist.txt")), "Restart search");
                    check(Arrays.equals(get("/document/view?name=persist.txt").body(), utf8("persistent restart content")), "Restart bytes");
                    status(admin("DELETE", "persist.txt", null), 200);
                }
                try (DocumentStore probe = new DocumentStore(ROOT)) {
                    check(probe.listDocumentNames().equals(List.of("b.txt", "z.txt")), "Restart deletion");
                }
            });
            run("Bind failure releases the newly acquired store lock", () -> {
                HttpServer occupied = HttpServer.create(new InetSocketAddress("127.0.0.1", 8080), 0);
                occupied.start();
                try {
                    try { SearchServer.start(new String[] {"--managed"}); throw new AssertionError("Bind should fail"); }
                    catch (IOException expected) { }
                    try (DocumentStore probe = new DocumentStore(ROOT)) { check(!probe.listDocumentNames().isEmpty(), "Lock leaked"); }
                } finally { occupied.stop(0); }
            });
            run("Missing web assets fail startup without retaining the store lock", () -> {
                Path asset = Path.of("web", "app.js");
                Path saved = Path.of("web", "app.js.saved");
                Files.move(asset, saved);
                try {
                    try { SearchServer.start(new String[] {"--managed"}); throw new AssertionError("Missing asset accepted"); }
                    catch (IOException expected) { }
                    try (DocumentStore probe = new DocumentStore(ROOT)) { probe.listDocumentNames(); }
                } finally { Files.move(saved, asset); }
            });
            run("Missing managed-only assets release the startup storage lock", () -> {
                Path asset = Path.of("web", "admin.js"), saved = Path.of("web", "admin.js.saved");
                Files.move(asset, saved);
                try {
                    try { SearchServer.start(new String[] {"--managed"}); throw new AssertionError("Missing manager asset accepted"); }
                    catch (IOException expected) { }
                    try (DocumentStore probe = new DocumentStore(ROOT)) { probe.listDocumentNames(); }
                } finally { Files.move(saved, asset); }
            });
            ocrTests();
            mixedTests();
            organizationTests();
        }
        System.out.println("Administrative HTTP: total passed: " + passed + "; total failed: " + failed);
        if (failed > 0) { System.exit(1); }
    }

    private static void organizationTests() throws Exception {
        String form = "application/x-www-form-urlencoded";
        String route = OrganizationHttp.ROUTE;
        byte[] create = utf8("action=create-category&label=" + encode("পাঠাগার <Reading>"));
        try (var server = SearchServer.start(new String[] {"--managed"})) {
            run("Organization operations require local authorization and a valid bounded form", () -> {
                status(request("POST", route, create, false, form), 401);
                status(request("GET", ROUTE + "?organization=1", null, false, null), 401);
                status(CLIENT.send(HttpRequest.newBuilder(URI.create(BASE + route)).header("Content-Type", form)
                        .header("Authorization", "Bearer " + "x".repeat(40))
                        .POST(HttpRequest.BodyPublishers.ofByteArray(create)).build(), HttpResponse.BodyHandlers.ofByteArray()), 401);
                status(request("POST", route, create, true, "text/plain"), 415);
                status(request("POST", route, utf8("x".repeat(16385)), true, form), 413);
                status(request("POST", route, utf8("action=create-category&label=a&label=b"), true, form), 400);
                status(request("POST", route, create, true, form), 200);
            });
            run("Category HTTP filtering, administrative metrics, safe rename and stale links", () -> {
                var categories = text(get("/categories"));
                var id = Pattern.compile("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}").matcher(categories);
                check(id.find() && categories.contains("পাঠাগার <Reading>") && !categories.contains("\"count\""), "Public labels only");
                String category = id.group();
                byte[] selected = utf8("harbor lantern বাংলা");
                status(admin("POST", "org-first.txt", utf8("harbor harbor harbor lantern বাংলা")), 201);
                status(admin("POST", "org-second.txt", selected), 201);
                status(request("POST", route, utf8("action=assign&name=org-second.txt&category=" + category
                        + "&tag=" + encode("<draft>") + "&tag=" + encode("বাংলা")), true, form), 200);
                check(names(get("/search?q=harbor&k=1")).equals(List.of("org-first.txt"))
                        && names(get("/search?q=harbor&k=1&category=" + category)).equals(List.of("org-second.txt")),
                        "Filtered Top 1 selects the eligible lower-ranked candidate");
                var fuzzy = get("/search?q=harbr&mode=fuzzy&k=1&category=" + category);
                check(names(fuzzy).equals(List.of("org-second.txt")) && text(fuzzy).contains("\"matchedTerms\":[\"harbor\"]"),
                        "Filtered classical preview terms");
                status(get("/search?q=harbor&category=unknown"), 400);
                status(get("/search?q=harbor&category=&category=" + category), 400);
                String stats = text(request("GET", ROUTE + "?organization=1", null, true, null));
                check(stats.contains("\"tags\":[\"<draft>\",\"বাংলা\"]") && stats.contains("\"name\":\"পাঠাগার <Reading>\",\"count\":1")
                        && stats.contains("\"formats\":{\"TXT\":4}") && stats.contains("\"sources\":{\"NATIVE\":4}"), "Dashboard from published generation");
                status(request("POST", route, utf8("action=delete-category&category=" + category), true, form), 400);
                status(request("POST", route, utf8("action=rename-document&name=org-second.txt&target=org-first.txt"), true, form), 409);
                status(request("POST", route, utf8("action=rename-document&name=org-second.txt&target=org-renamed.txt"), true, form), 200);
                status(get("/document/text?name=org-second.txt"), 404);
                check(Arrays.equals(selected, get("/document/download?name=org-renamed.txt").body())
                        && names(get("/search?q=harbor&k=1&category=" + category)).equals(List.of("org-renamed.txt")),
                        "Rename reader, download and search agree");
            });
        }
    }

    private static void managedTests() throws Exception {
        try (var server = SearchServer.start(new String[] {"--managed"})) {
            run("Managed mode serves the manager assets without credentials in their contents", () -> {
                assertPageMode("/?mode=managed-mixed", "index.html", "managed");
                assertPageMode("/admin.html?mode=managed-mixed", "admin.html", "managed");
                for (String asset : List.of("admin.html", "admin.js", "admin.css")) {
                    var response = get("/" + asset);
                    status(response, 200);
                    String expected = expectedAsset(asset, "managed");
                    check(text(response).equals(expected), "Asset bytes");
                    check(!text(response).contains(TOKEN), "Credential in an asset");
                    check(response.headers().firstValue("Cache-Control").orElse("").equals("no-store"), "Asset cache policy");
                    check(response.headers().firstValue("X-Content-Type-Options").orElse("").equals("nosniff"), "Asset MIME guard");
                    check(response.headers().firstValue("Content-Security-Policy").orElse("").contains("frame-ancestors 'none'"), "Manager framing policy");
                }
                check(get("/admin.html").headers().firstValue("Content-Type").orElse("").contains("text/html"), "HTML type");
                check(get("/admin.js").headers().firstValue("Content-Type").orElse("").contains("text/javascript"), "JS type");
                check(get("/admin.css").headers().firstValue("Content-Type").orElse("").contains("text/css"), "CSS type");
            });
            run("Managed asset routes remain exact and GET-only", () -> {
                for (String path : List.of("/admin.html", "/admin.js", "/admin.css")) {
                    var response = request("POST", path, null, false, null);
                    status(response, 405);
                    check(response.headers().firstValue("Allow").orElse("").equals("GET"), "Asset Allow");
                    status(get(path + "/extra"), 404);
                }
                status(get("/admin%2Ehtml"), 404);
                status(get("/admin.js.map"), 404);
                status(request("GET", ROUTE, null, false, null), 401);
            });
            run("Managed startup serves an empty inventory and owns exactly one store", () -> {
                status(get("/health"), 200);
                check(text(request("GET", ROUTE, null, true, null)).equals("{\"documents\":[]}"), "Empty inventory");
                try { new DocumentStore(ROOT).close(); throw new AssertionError("Second store opened"); }
                catch (IOException expected) { }
            });
            run("Every administrative method requires a valid bearer token", () -> {
                for (String method : List.of("GET", "POST", "PUT", "DELETE")) {
                    var response = request(method, ROUTE + (method.equals("GET") ? "" : "?name=a.txt"), utf8("alpha"), false, "text/plain");
                    status(response, 401);
                    check(response.headers().firstValue("WWW-Authenticate").orElse("").startsWith("Bearer"), "Challenge");
                }
                for (String value : List.of("Bearer " + "x".repeat(32), "Basic " + TOKEN, "Bearer short")) {
                    status(custom("GET", ROUTE, null, "Authorization", value), 401);
                }
                status(custom("GET", ROUTE, null, "Cookie", "token=" + TOKEN), 401);
                status(request("GET", ROUTE + "?token=" + TOKEN, null, false, null), 401);
                check(raw("GET " + ROUTE + " HTTP/1.1\r\nHost: 127.0.0.1:8080\r\nAuthorization: Bearer " + TOKEN
                        + "\r\nAuthorization: Bearer " + TOKEN + "\r\n\r\n").startsWith("HTTP/1.1 401"), "Duplicate authorization");
                check(raw("POST " + ROUTE + "?name=a.txt HTTP/1.1\r\nHost: 127.0.0.1:8080\r\nContent-Length: 9999999\r\n\r\n")
                        .startsWith("HTTP/1.1 401"), "Authentication must precede reading an untrusted body");
            });
            run("Foreign, opaque and duplicate Origins are rejected before mutation", () -> {
                for (String origin : List.of("http://example.com", "null", "http://localhost:8080", BASE + "/")) {
                    status(custom("POST", ROUTE + "?name=a.txt", utf8("alpha"), "Authorization", "Bearer " + TOKEN,
                            "Content-Type", "text/plain", "Origin", origin), 403);
                }
                status(custom("GET", ROUTE, null, "Authorization", "Bearer " + TOKEN,
                        "Origin", BASE, "Origin", BASE), 403);
            });
            run("A foreign Host is forbidden even with valid credentials", () -> {
                check(raw("GET " + ROUTE + " HTTP/1.1\r\nHost: evil.example\r\nAuthorization: Bearer " + TOKEN
                        + "\r\n\r\n").startsWith("HTTP/1.1 403"), "Host guard");
            });
            run("Authorized local-origin listing is private JSON without CORS", () -> {
                var response = custom("GET", ROUTE, null, "Authorization", "Bearer " + TOKEN, "Origin", BASE);
                status(response, 200);
                check(response.headers().firstValue("Content-Type").orElse("").contains("application/json"), "JSON type");
                check(response.headers().firstValue("Cache-Control").orElse("").equals("no-store"), "Cache policy");
                check(response.headers().firstValue("X-Content-Type-Options").orElse("").equals("nosniff"), "Sniffing");
                check(response.headers().firstValue("Access-Control-Allow-Origin").isEmpty(), "CORS enabled");
            });
            run("Upload completes index publication and preserves original UTF-8 bytes", () -> {
                var response = admin("POST", "a.txt", ORIGINAL);
                status(response, 201);
                check(text(response).equals("{\"status\":\"created\",\"filename\":\"a.txt\"}"), "Create schema");
                check(names(search("obsolete", "keyword")).equals(List.of("a.txt")), "Uploaded search");
                check(Arrays.equals(get("/document/view?name=a.txt").body(), ORIGINAL), "View bytes");
                check(Arrays.equals(get("/document/download?name=a.txt").body(), ORIGINAL), "Download bytes");
                check(Arrays.equals(Files.readAllBytes(ROOT.resolve("a.txt")), ORIGINAL), "Persistent bytes");
            });
            run("Multiple uploads produce deterministic public ranking and inventory", () -> {
                status(admin("POST", "z.txt", utf8("gamma delta")), 201);
                status(admin("POST", "b.txt", utf8("beta gamma alpha")), 201);
                check(text(request("GET", ROUTE, null, true, null)).equals("{\"documents\":[\"a.txt\",\"b.txt\",\"z.txt\"]}"), "Inventory order");
                check(names(search("alpha", "keyword")).equals(List.of("a.txt", "b.txt")), "Keyword ranking");
                check(names(search("old phrase", "phrase")).equals(List.of("a.txt")), "Initial phrase");
            });
            run("Top-K returns the exact ranked prefix and scores", () -> assertTopK("alpha gamma"));
            run("Duplicate and case-colliding additions return conflict", () -> {
                for (String name : List.of("a.txt", "A.TXT")) { status(admin("POST", name, utf8("corrupt")), 409); }
            });
            run("Missing replacement and deletion return not found", () -> {
                status(admin("PUT", "missing.txt", utf8("alpha")), 404);
                status(admin("DELETE", "missing.txt", null), 404);
            });
            run("Strict queries reject duplicate, unexpected and malformed parameters", () -> {
                status(request("POST", ROUTE, utf8("corrupt"), true, "text/plain"), 400);
                for (String query : List.of("", "name", "name=a.txt&name=b.txt", "name=a.txt&x=1", "x=1",
                        "name=", "name=%C3%28", "name=a.txt&", "name=a.txt=bad")) {
                    status(request("POST", ROUTE + "?" + query, utf8("corrupt"), true, "text/plain"), 400);
                }
                status(request("GET", ROUTE + "?name=a.txt", null, true, null), 400);
                for (String method : List.of("PUT", "DELETE")) {
                    status(request(method, ROUTE + "?name=a.txt&name=b.txt", null, true, "text/plain"), 400);
                }
                String malformed = raw("POST " + ROUTE + "?name=%ZZ HTTP/1.1\r\nHost: 127.0.0.1:8080\r\nContent-Length: 0\r\n\r\n");
                check(malformed.startsWith("HTTP/1.1 400"), "Invalid percent escape");
            });
            run("Unsafe filenames cannot escape or create unsupported files", () -> {
                for (String name : List.of("../escape.txt", "x/y.txt", "C:\\a.txt", "CON.txt", "x.txt:ads", "x.pdf", "x.txt.", "x.txt ", "x\u0000.txt")) {
                    status(admin("POST", name, utf8("corrupt")), 400);
                }
            });
            run("Safe Unicode filenames round-trip through the administrative API", () -> {
                String name = "বাংলা notes.txt";
                status(admin("POST", name, utf8("unicode filename")), 201);
                check(names(search("unicode", "keyword")).equals(List.of(name)), "Unicode filename search");
                status(admin("DELETE", name, null), 200);
            });
            run("Malformed UTF-8 and NUL text are rejected without publication", () -> {
                status(admin("POST", "bad.txt", new byte[] {(byte) 0xc3, 0x28}), 400);
                status(admin("PUT", "a.txt", utf8("bad\u0000text")), 400);
            });
            run("Unsupported media types, charsets and encodings are rejected", () -> {
                for (String type : new String[] {null, "application/json", "multipart/form-data", "text/plain; charset=iso-8859-1", "text/plain; x=y"}) {
                    status(request("POST", ROUTE + "?name=bad.txt", utf8("corrupt"), true, type), 415);
                }
                status(custom("POST", ROUTE + "?name=bad.txt", utf8("corrupt"), "Authorization", "Bearer " + TOKEN,
                        "Content-Type", "text/plain", "Content-Encoding", "gzip"), 415);
            });
            run("Declared oversized bodies are rejected without waiting for their bytes", () -> {
                String response = raw("POST " + ROUTE + "?name=large.txt HTTP/1.1\r\nHost: 127.0.0.1:8080\r\nAuthorization: Bearer "
                        + TOKEN + "\r\nContent-Type: text/plain\r\nContent-Length: " + (DocumentStore.DEFAULT_MAX_DOCUMENT_BYTES + 1) + "\r\n\r\n");
                check(response.startsWith("HTTP/1.1 413"), "Declared oversized body");
            });
            run("Chunked bodies are bounded without trusting Content-Length", () -> {
                byte[] oversized = new byte[DocumentStore.DEFAULT_MAX_DOCUMENT_BYTES + 1];
                Arrays.fill(oversized, (byte) 'x');
                var request = HttpRequest.newBuilder(URI.create(BASE + ROUTE + "?name=large.txt"))
                        .timeout(Duration.ofSeconds(8)).header("Authorization", "Bearer " + TOKEN)
                        .header("Content-Type", "text/plain")
                        .POST(HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(oversized))).build();
                status(CLIENT.send(request, HttpResponse.BodyHandlers.ofByteArray()), 413);
            });
            run("Malformed body framing is rejected without touching storage", () -> {
                String response = raw("POST " + ROUTE + "?name=bad.txt HTTP/1.1\r\nHost: 127.0.0.1:8080\r\nAuthorization: Bearer "
                        + TOKEN + "\r\nContent-Type: text/plain\r\nTransfer-Encoding: chunked\r\n\r\nZ\r\nbad\r\n0\r\n\r\n");
                check(response.startsWith("HTTP/1.1 400"), "Malformed chunk framing");
                response = raw("PUT " + ROUTE + "?name=a.txt HTTP/1.1\r\nHost: 127.0.0.1:8080\r\nAuthorization: Bearer "
                        + TOKEN + "\r\nContent-Type: text/plain\r\nContent-Length: 100\r\n\r\nshort");
                check(response.startsWith("HTTP/1.1 400"), "Truncated body with dishonest length");
            });
            run("The inclusive byte limit and empty documents are supported", () -> {
                byte[] limit = new byte[DocumentStore.DEFAULT_MAX_DOCUMENT_BYTES];
                Arrays.fill(limit, (byte) ' ');
                status(admin("POST", "limit.txt", limit), 201);
                check(Arrays.equals(get("/document/view?name=limit.txt").body(), limit), "Inclusive limit bytes");
                status(admin("DELETE", "limit.txt", null), 200);
                status(admin("POST", "empty.txt", new byte[0]), 201);
                var response = get("/document/view?name=empty.txt");
                status(response, 200);
                check(response.body().length == 0, "Empty view");
                status(admin("DELETE", "empty.txt", null), 200);
            });
            run("Exact route and method handling preserve Allow headers", () -> {
                var response = request("PATCH", ROUTE, null, true, null);
                status(response, 405);
                check(response.headers().firstValue("Allow").orElse("").equals("GET, POST, PUT, DELETE"), "Allow");
                status(request("OPTIONS", ROUTE, null, true, null), 405);
                for (String path : List.of(ROUTE + "/", ROUTE + "Extra", "/admin/reload", "/admin/%64ocuments")) {
                    status(request("GET", path, null, true, null), 404);
                }
            });
            run("Private staging files and arbitrary paths cannot be read over HTTP", () -> {
                for (String path : List.of("/data/managed/a.txt", "/data/managed/.iit-store/previous", "/.iit-store/lock")) {
                    status(get(path), 404);
                }
                status(get("/document/view?name=previous"), 404);
                status(get("/document/view?name=.iit-store%2Fprevious"), 400);
            });
            run("GET and DELETE bodies are rejected before mutation", () -> {
                status(request("GET", ROUTE, utf8("unexpected"), true, null), 400);
                status(admin("DELETE", "a.txt", utf8("unexpected")), 400);
            });
            run("All rejected operations preserve disk, bytes and searchable content", () -> {
                check(Arrays.equals(Files.readAllBytes(ROOT.resolve("a.txt")), ORIGINAL), "Disk changed");
                check(Arrays.equals(get("/document/view?name=a.txt").body(), ORIGINAL), "Indexed bytes changed");
                check(names(search("obsolete", "keyword")).equals(List.of("a.txt")), "Search changed");
                check(text(request("GET", ROUTE, null, true, null)).equals("{\"documents\":[\"a.txt\",\"b.txt\",\"z.txt\"]}"), "Unexpected file published");
                try (var files = Files.list(ROOT)) {
                    check(files.map(p -> p.getFileName().toString()).sorted().toList()
                            .equals(List.of(".iit-store", "a.txt", "b.txt", "z.txt")), "Rejected request wrote a file");
                }
            });
            run("Replacement removes obsolete keyword and phrase matches immediately", () -> {
                status(admin("PUT", "a.txt", utf8("renewed green campus alpha")), 200);
                check(names(search("obsolete", "keyword")).isEmpty(), "Old keyword");
                check(names(search("old phrase", "phrase")).isEmpty(), "Old phrase");
                check(names(search("green campus", "phrase")).equals(List.of("a.txt")), "New phrase");
                check(names(search("renewed AND alpha OR beta", "boolean")).equals(List.of("a.txt", "b.txt")), "New Boolean");
                check(Arrays.equals(get("/document/view?name=a.txt").body(), utf8("renewed green campus alpha")), "Replacement bytes");
                assertTopK("alpha gamma");
            });
            run("Storage conflicts return safe service errors and preserve published state", () -> {
                Path external = ROOT.resolve("external.txt");
                Files.writeString(external, "external content");
                try {
                    var response = admin("PUT", "a.txt", utf8("corrupt"));
                    status(response, 503);
                    String message = text(response);
                    check(!message.contains(ROOT.toAbsolutePath().toString()) && !message.contains("Exception")
                            && !message.contains(TOKEN) && !message.contains(".iit-store"), "Error leaked details");
                    check(names(search("renewed", "keyword")).equals(List.of("a.txt")), "Conflict changed index");
                } finally { Files.delete(external); }
            });
            run("Failed HTTP preparation keeps disk and old search results", () -> {
                SearchEngine engine = ownedStore(server).getSearchEngine();
                setProcessor(engine, new TextProcessor() {
                    public List<String> tokenize(String text) {
                        if (text.equals("indexfailure")) { throw new IllegalStateException("Injected failure"); }
                        return super.tokenize(text);
                    }
                });
                try {
                    status(admin("PUT", "a.txt", utf8("indexfailure")), 503);
                    check(Files.readString(ROOT.resolve("a.txt")).equals("renewed green campus alpha"), "Failed rebuild disk");
                    check(names(search("renewed", "keyword")).equals(List.of("a.txt")), "Failed rebuild publication");
                } finally { setProcessor(engine, new TextProcessor()); }
            });
            run("Failed HTTP verification after a move rolls back the original", () -> {
                DocumentStore store = ownedStore(server);
                Field field = DocumentStore.class.getDeclaredField("afterMove");
                field.setAccessible(true);
                Object original = field.get(store);
                field.set(store, (DocumentStore.AfterMove) () -> {
                    check(Files.readString(ROOT.resolve("a.txt")).equals("latefailure"), "Move did not occur");
                    throw new IOException("Injected post-move verification failure");
                });
                try {
                    status(admin("PUT", "a.txt", utf8("latefailure")), 503);
                    check(Files.readString(ROOT.resolve("a.txt")).equals("renewed green campus alpha"), "Rollback disk");
                    check(names(search("renewed", "keyword")).equals(List.of("a.txt")), "Rollback publication");
                } finally { field.set(store, original); }
            });
            run("Public HTTP searches overlap a paused rebuild and retain the old snapshot", () -> overlappingRequests(server));
            run("Concurrent HTTP mutations serialize without losing either update", () -> serializedRequests(server));
            run("Deletion removes keyword, phrase, Boolean and indexed byte access", () -> {
                status(admin("DELETE", "a.txt", null), 200);
                for (String mode : List.of("keyword", "phrase", "boolean")) {
                    check(names(search("parallel", mode)).isEmpty(), "Deleted " + mode);
                }
                status(get("/document/view?name=a.txt"), 404);
                status(get("/document/download?name=a.txt"), 404);
                check(!Files.exists(ROOT.resolve("a.txt")), "Deleted disk content");
                check(ownedStore(server).getSearchEngine().getPositionalPostings("parallel").isEmpty(), "Deleted positions");
            });
            run("Completed uploads are durable before the success response", () -> {
                status(admin("POST", "persist.txt", utf8("persistent restart content")), 201);
                check(Files.readString(ROOT.resolve("persist.txt")).equals("persistent restart content"), "Persistent upload");
            });
        }
    }


    private static void mixedTests() throws Exception {
        String canonical = "alpha and beta alpha";
        String unicode = canonical + " বাংলা";
        byte[] txt = utf8("\ufeff" + canonical + "\r\n");
        byte[] pdf = PdfTextExtractorTests.pdf(canonical);
        byte[] docx = DocxTextExtractorTests.documentWithText(unicode);
        try (var server = SearchServer.start(new String[] {"--managed-mixed"})) {
            run("Mixed mode serves the browser assets with its actual capability and owns a separate collection", () -> {
                status(get("/health"), 200);
                status(request("GET", ROUTE, null, false, null), 401);
                check(text(request("GET", ROUTE, null, true, null)).equals("{\"documents\":[]}"), "Mixed inventory");
                check(names(search("serialized", "keyword")).isEmpty(), "TXT-only collection leaked");
                check(Files.readString(ROOT.resolve("b.txt")).contains("serialized"), "TXT-only original changed");
                try (DocumentStore unused = DocumentStore.openMixed(MIXED_ROOT)) {
                    throw new AssertionError("Mixed mode did not own the collection lock");
                } catch (IOException expected) { }
                assertPageMode("/?mode=managed", "index.html", "managed-mixed");
                assertPageMode("/admin.html?mode=default", "admin.html", "managed-mixed");
                for (String file : List.of("app.js", "styles.css", "reader.html", "reader.js",
                        "highlight.js", "document-ui.js", "ui.js", "admin.js", "admin.css")) {
                    var asset = get("/" + file);
                    status(asset, 200);
                    check(Arrays.equals(asset.body(), Files.readAllBytes(Path.of("web", file))), "Wrong asset bytes for " + file);
                    if (file.startsWith("admin.")) {
                        check(header(asset, "Cache-Control").equals("no-store")
                                && header(asset, "X-Content-Type-Options").equals("nosniff")
                                && header(asset, "Content-Security-Policy").contains("frame-ancestors 'none'"),
                                "Manager security headers");
                    }
                }
                for (String path : List.of("/", "/app.js", "/styles.css", "/reader.html", "/reader.js",
                        "/highlight.js", "/document-ui.js", "/ui.js", "/admin.html", "/admin.js", "/admin.css")) {
                    var rejection = request("POST", path, null, true, null);
                    status(rejection, 405);
                    check(header(rejection, "Allow").equals("GET"), "Browser asset Allow");
                }
                status(get("/document-ui.js/extra"), 404);
            });
            run("Mixed administration keeps auth, Host, Origin, method and exact route checks", () -> {
                status(custom("GET", ROUTE, null, "Authorization", "Bearer " + TOKEN,
                        "Authorization", "Bearer " + TOKEN), 401);
                status(custom("POST", ROUTE + "?name=forbidden.pdf", pdf, "Authorization", "Bearer " + TOKEN,
                        "Origin", "https://example.invalid", "Content-Type", PDF), 403);
                status(custom("GET", ROUTE, null, "Authorization", "Bearer " + TOKEN,
                        "Origin", BASE, "Origin", BASE), 403);
                check(raw("GET " + ROUTE + " HTTP/1.1\r\nHost: foreign.invalid\r\nAuthorization: Bearer "
                        + TOKEN + "\r\n\r\n").startsWith("HTTP/1.1 403"), "Foreign Host");
                status(request("PATCH", ROUTE, null, true, null), 405);
                status(request("GET", ROUTE + "/", null, true, null), 404);
                status(request("POST", ROUTE + "?name=twice.pdf&name=other.pdf", pdf, true, PDF), 400);
                status(request("POST", ROUTE + "?name=..%2Fescape.pdf", pdf, true, PDF), 400);
                status(request("POST", ROUTE + "?name=CON.pdf", pdf, true, PDF), 400);
            });
            run("Raw TXT, PDF and DOCX upload with exact names and sorted inventory", () -> {
                var created = upload("POST", "a.TxT", txt, "text/plain; CHARSET=\"UTF-8\"");
                status(created, 201);
                check(text(created).equals("{\"status\":\"created\",\"filename\":\"a.TxT\"}"), "Create schema");
                status(upload("POST", "b.PdF", pdf, "Application/PDF"), 201);
                status(custom("POST", ROUTE + "?name=" + encode("বাংলা.DoCx"), docx, "Authorization",
                        "Bearer " + TOKEN, "Content-Type", DOCX, "Content-Encoding", "Identity", "Origin", BASE), 201);
                status(upload("POST", "empty.txt", new byte[0], "text/plain"), 201);
                status(upload("POST", "other.txt", utf8("omega beta"), "text/plain"), 201);
                var inventory = request("GET", ROUTE, null, true, null);
                status(inventory, 200);
                check(text(inventory).equals("{\"documents\":[\"a.TxT\",\"b.PdF\",\"empty.txt\",\"other.txt\",\"বাংলা.DoCx\"]}"),
                        "Sorted string inventory");
                status(upload("POST", "B.pdf", pdf, PDF), 409);
                status(upload("PUT", "b.pdf", pdf, PDF), 404);
            });
            run("Mixed ranking, phrase, Boolean precedence and top-K retain existing semantics", () -> {
                var keyword = search("alpha beta alpha", "keyword");
                check(names(keyword).equals(List.of("a.TxT", "b.PdF", "বাংলা.DoCx", "other.txt")), "Mixed ranking");
                double alpha = Math.log(6.0 / 4.0) + 1.0;
                double beta = Math.log(6.0 / 5.0) + 1.0;
                var scores = results(keyword);
                for (int i = 0; i < scores.size(); i++) {
                    double expected = i < 3 ? 2 * alpha + beta : beta;
                    check(scores.get(i).endsWith(",\"score\":" + expected + "}"), "Raw TF-IDF score");
                }
                assertTopK("alpha beta alpha");
                check(names(search("alpha and beta", "phrase")).equals(List.of("a.TxT", "b.PdF", "বাংলা.DoCx")),
                        "Phrase positions");
                check(names(search("omega OR alpha AND beta", "boolean"))
                        .equals(List.of("a.TxT", "b.PdF", "other.txt", "বাংলা.DoCx")), "Boolean precedence");
            });
            run("Canonical responses preserve exact UTF-8, empty TXT and strict routing", () -> {
                assertCanonical("a.TxT", txt);
                assertCanonical("b.PdF", utf8(canonical));
                assertCanonical("বাংলা.DoCx", utf8(unicode));
                assertCanonical("empty.txt", new byte[0]);
                status(get("/document/text?name=b.pdf"), 404);
                status(get("/document/text?name=b.PdF&extra=1"), 400);
                status(get("/document/text?name=%FF"), 400);
                status(get("/document/text?name=%2e%2e%2fx.pdf"), 400);
                status(get("/document/text/?name=b.PdF"), 404);
                var head = request("HEAD", "/document/text?name=b.PdF", null, false, null);
                status(head, 405);
                check(header(head, "Allow").equals("GET"), "Canonical Allow");
            });
            run("Downloads preserve exact originals and binary view is refused", () -> {
                assertDownload("a.TxT", txt, "text/plain; charset=utf-8", "a.TxT");
                assertDownload("b.PdF", pdf, PDF, "b.PdF");
                assertDownload("বাংলা.DoCx", docx, DOCX, "_____.DoCx");
                var view = get("/document/view?name=a.TxT");
                status(view, 200);
                check(Arrays.equals(view.body(), txt) && header(view, "Content-Disposition").isEmpty(), "TXT view changed");
                for (String name : List.of("b.PdF", "বাংলা.DoCx")) {
                    var response = get("/document/view?name=" + encode(name));
                    status(response, 415);
                    check(header(response, "Content-Type").equals("application/json; charset=utf-8")
                            && text(response).contains("/document/text") && text(response).contains("/document/download")
                            && header(response, "Content-Disposition").isEmpty(), "Binary view response");
                }
            });
            run("Repaired PDF is searchable and rejected PDF replacement preserves canonical text and original", () -> {
                byte[] repaired = PdfFidelityTests.mixedPdf();
                status(upload("POST", "clusters.pdf", repaired, PDF), 201);
                check(names(search(PdfFidelityTests.PHRASE, "phrase")).contains("clusters.pdf"), "Repaired phrase");
                check(names(search("সোনার AND Harbor", "boolean")).contains("clusters.pdf"), "Mixed words");
                assertCanonical("clusters.pdf", utf8(PdfFidelityTests.MIXED));
                assertDownload("clusters.pdf", repaired, PDF, "clusters.pdf");
                var legacy = upload("PUT", "clusters.pdf", PdfFidelityTests.mapped("ABC", false, true), PDF);
                status(legacy, 400);
                check(legacy.headers().firstValue("X-Document-Rejection").orElse("").equals("pdf-legacy-font")
                        && text(legacy).contains("Unicode PDF"), "Legacy rejection and guidance");
                var scan = upload("PUT", "clusters.pdf", PdfTextExtractorTests.imagePdf(false), PDF);
                status(scan, 503);
                check(scan.headers().firstValue("X-Document-Rejection").orElse("").equals("ocr-unavailable"),
                        "Image-only response identifies disabled OCR");
                assertCanonical("clusters.pdf", utf8(PdfFidelityTests.MIXED));
                assertDownload("clusters.pdf", repaired, PDF, "clusters.pdf");
                status(request("DELETE", ROUTE + "?name=clusters.pdf", null, true, null), 200);
                check(!names(search(PdfFidelityTests.PHRASE, "phrase")).contains("clusters.pdf"), "Deleted repaired PDF");
            });
            run("Bilingual mixed formats support Unicode HTTP retrieval and exact originals", () -> {
                String content = "\u09ac\u09be\u0982\u09b2\u09be harbor \u09a1\u09bc";
                byte[] unicodeTxt = utf8(content);
                byte[] unicodeDocx = DocxTextExtractorTests.documentWithText(content);
                byte[] unicodePdf = PdfTextExtractorTests.mappedPdf(content, 1, 1);
                String pdfText = PdfTextExtractor.extract(unicodePdf);
                check(pdfText.equals(content), "PDF ToUnicode extraction differs");
                status(upload("POST", "\u09a8\u09a6\u09c0.txt", unicodeTxt, "text/plain"), 201);
                status(upload("POST", "unicode.docx", unicodeDocx, DOCX), 201);
                status(upload("POST", "unicode.pdf", unicodePdf, PDF), 201);
                for (String mode : List.of("keyword", "boolean", "phrase")) {
                    String query = mode.equals("boolean") ? "\u09ac\u09be\u0982\u09b2\u09be AND harbor"
                            : "\u09ac\u09be\u0982\u09b2\u09be harbor";
                    var response = search(query, mode);
                    status(response, 200);
                    check(text(response).contains("\"query\":\"" + query + "\""), "UTF-8 JSON query");
                    check(names(response).containsAll(List.of("\u09a8\u09a6\u09c0.txt", "unicode.docx", "unicode.pdf")),
                            "Mixed Unicode matches in " + mode);
                }
                assertTopK("\u09ac\u09be\u0982\u09b2\u09be harbor");
                check(names(search("\u09dc", "keyword")).containsAll(
                        List.of("\u09a8\u09a6\u09c0.txt", "unicode.docx", "unicode.pdf")), "Canonical equivalence");
                assertCanonical("\u09a8\u09a6\u09c0.txt", unicodeTxt);
                assertCanonical("unicode.docx", utf8(content));
                assertCanonical("unicode.pdf", utf8(content));
                check(Arrays.equals(get("/document/download?name=" + encode("\u09a8\u09a6\u09c0.txt")).body(), unicodeTxt),
                        "TXT original");
                check(Arrays.equals(get("/document/download?name=unicode.docx").body(), unicodeDocx), "DOCX original");
                check(Arrays.equals(get("/document/download?name=unicode.pdf").body(), unicodePdf), "PDF original");
                for (String name : List.of("\u09a8\u09a6\u09c0.txt", "unicode.docx", "unicode.pdf")) {
                    status(admin("DELETE", name, null), 200);
                }
            });
            run("MIME, byte-format and legacy DOC rejection preserve the collection", () -> {
                status(upload("POST", "bad.pdf", pdf, "text/plain"), 415);
                status(upload("POST", "bad.pdf", pdf, PDF + "; charset=utf-8"), 415);
                status(upload("POST", "bad.docx", docx, DOCX + "; a=b"), 415);
                status(custom("POST", ROUTE + "?name=bad.pdf", pdf, "Authorization", "Bearer " + TOKEN,
                        "Content-Type", PDF, "Content-Type", PDF), 415);
                status(custom("POST", ROUTE + "?name=bad.pdf", pdf, "Authorization", "Bearer " + TOKEN,
                        "Content-Type", PDF, "Content-Encoding", "gzip"), 415);
                status(custom("POST", ROUTE + "?name=bad.pdf", pdf, "Authorization", "Bearer " + TOKEN,
                        "Content-Type", PDF, "Content-Encoding", "identity", "Content-Encoding", "identity"), 415);
                status(upload("POST", "legacy.DOC", docx, "application/msword"), 400);
                status(upload("POST", "unknown.bin", pdf, PDF), 400);
                status(upload("POST", "bad.docx", pdf, DOCX), 400);
                status(upload("POST", "bad.pdf", utf8("not a PDF"), PDF), 400);
                status(upload("PUT", "b.PdF", docx, PDF), 400);
                status(upload("PUT", "b.PdF", docx, DOCX), 415);
                status(upload("POST", "blank.pdf", PdfTextExtractorTests.pdf((String) null), PDF), 400);
                status(upload("POST", "blank.docx", DocxTextExtractorTests.documentWithText(" "), DOCX), 400);
                check(Arrays.equals(Files.readAllBytes(MIXED_ROOT.resolve("b.PdF")), pdf), "PDF changed after rejection");
                assertCanonical("b.PdF", utf8(canonical));
                status(get("/document/text?name=bad.pdf"), 404);
            });
            run("Mixed declared, streamed and parser resource limits return sanitized 413", () -> {
                int cap = DocumentStore.DEFAULT_MAX_DOCUMENT_BYTES;
                String oversized = raw("POST " + ROUTE + "?name=large.pdf HTTP/1.1\r\nHost: 127.0.0.1:8080\r\nAuthorization: Bearer "
                        + TOKEN + "\r\nContent-Type: " + PDF + "\r\nContent-Length: " + (cap + 1) + "\r\n\r\n");
                check(oversized.startsWith("HTTP/1.1 413"), "Declared binary size");
                status(chunked("large.pdf", PDF, Arrays.copyOf(pdf, cap + 1)), 413);
                status(chunked("chunked.pdf", PDF, pdf), 201);
                status(upload("DELETE", "chunked.pdf", null, null), 200);
                var pages = upload("POST", "pages.pdf", PdfTextExtractorTests.pdf(new String[51]), PDF);
                status(pages, 413);
                check(text(pages).equals("{\"error\":\"Document extraction resource limit exceeded.\"}"), "Parser limit classification");
                check(!Files.exists(MIXED_ROOT.resolve("large.pdf")) && !Files.exists(MIXED_ROOT.resolve("pages.pdf")),
                        "Resource rejection touched disk");
            });
            run("Collection text and position limits return 413 with no publication", () -> {
                byte[] blanks = utf8(" ".repeat(1_000_000));
                status(upload("POST", "units.txt", blanks, "text/plain"), 201);
                var units = upload("POST", "excess.txt", blanks, "text/plain");
                status(units, 413);
                check(text(units).equals("{\"error\":\"Managed collection resource limit exceeded.\"}"), "Text unit classification");
                status(upload("DELETE", "units.txt", null, null), 200);
                status(upload("POST", "positions.txt", utf8("a ".repeat(500_000)), "text/plain"), 413);
                check(!Files.exists(MIXED_ROOT.resolve("excess.txt")) && !Files.exists(MIXED_ROOT.resolve("positions.txt")),
                        "Collection limit changed originals");
            });
            run("Failed mixed post-move verification rolls back exact bytes with 503", () -> {
                DocumentStore store = ownedStore(server);
                Field field = afterMoveField();
                Object previous = field.get(store);
                byte[] updated = PdfTextExtractorTests.pdf("rollback mixed");
                field.set(store, (DocumentStore.AfterMove) () -> {
                    check(Arrays.equals(Files.readAllBytes(MIXED_ROOT.resolve("b.PdF")), updated), "Move did not occur");
                    throw new IOException("Injected post-move failure");
                });
                try {
                    status(upload("PUT", "b.PdF", updated, PDF), 503);
                    check(Arrays.equals(Files.readAllBytes(MIXED_ROOT.resolve("b.PdF")), pdf), "Rollback did not restore PDF");
                    assertCanonical("b.PdF", utf8(canonical));
                    assertDownload("b.PdF", pdf, PDF, "b.PdF");
                } finally { field.set(store, previous); }
            });
            run("Mixed reads complete against the published generation during replacement", () ->
                    overlappingMixedReads(server, pdf, canonical));
            run("Mixed deletion preserves its status schema and removes both reads", () -> {
                var deleted = upload("DELETE", "বাংলা.DoCx", null, null);
                status(deleted, 200);
                check(text(deleted).equals("{\"status\":\"deleted\",\"filename\":\"বাংলা.DoCx\"}"), "Delete schema");
                status(get("/document/text?name=" + encode("বাংলা.DoCx")), 404);
                status(get("/document/download?name=" + encode("বাংলা.DoCx")), 404);
                check(!Files.exists(MIXED_ROOT.resolve("বাংলা.DoCx")), "Deleted original remains");
            });
        }
        run("Mixed restart restores the replacement and keeps stores separate", () -> {
            try (var server = SearchServer.start(new String[] {"--managed-mixed"})) {
                assertCanonical("b.PdF", utf8("fresh mixed content"));
                check(names(search("fresh", "keyword")).equals(List.of("b.PdF")), "Mixed reconstructed index");
                status(get("/document/text?name=" + encode("বাংলা.DoCx")), 404);
                for (String name : List.of("a.TxT", "b.PdF", "empty.txt", "other.txt")) {
                    status(upload("DELETE", name, null, null), 200);
                }
            }
            try (var server = SearchServer.start(new String[] {"--managed"})) {
                status(get("/admin.html"), 200);
                status(upload("POST", "b.PdF", pdf, PDF), 415);
                status(get("/document/text?name=b.PdF"), 404);
                assertCanonical("b.txt", Files.readAllBytes(ROOT.resolve("b.txt")));
            }
        });
        run("Mixed document count and aggregate original bytes map to 413", () -> {
            for (int i = 0; i < 250; i++) { Files.createFile(MIXED_ROOT.resolve("count-" + i + ".txt")); }
            try (var server = SearchServer.start(new String[] {"--managed-mixed"})) {
                status(upload("POST", "overflow.txt", utf8("overflow"), "text/plain"), 413);
                check(!Files.exists(MIXED_ROOT.resolve("overflow.txt")), "Count limit touched storage");
                Path external = Files.createFile(MIXED_ROOT.resolve("external.txt"));
                try {
                    status(upload("DELETE", "count-0.txt", null, null), 503);
                    check(Files.exists(MIXED_ROOT.resolve("count-0.txt")), "External drift allowed a mutation");
                } finally { Files.delete(external); }
            } finally {
                for (int i = 0; i < 250; i++) { Files.delete(MIXED_ROOT.resolve("count-" + i + ".txt")); }
            }
            byte[] exact = PdfTextExtractorTests.exactLimitPdf();
            for (int i = 0; i < 32; i++) { Files.write(MIXED_ROOT.resolve("volume-" + i + ".pdf"), exact); }
            try (var server = SearchServer.start(new String[] {"--managed-mixed"})) {
                status(upload("POST", "overflow.txt", utf8("overflow"), "text/plain"), 413);
                status(upload("PUT", "volume-0.pdf", exact, PDF), 200);
                assertDownload("volume-0.pdf", exact, PDF, "volume-0.pdf");
                check(!Files.exists(MIXED_ROOT.resolve("overflow.txt")), "Byte limit touched storage");
            }
        });
    }

    private static void ocrTests() throws Exception {
        run("Managed OCR publishes canonical mixed text and preserves original bytes across restart", () -> {
            byte[] png = OcrTests.image("png", 40, 40);
            byte[] pdf = OcrTests.scanPdf(true, 1, false);
            try (var server = SearchServer.start(new String[] {"--managed-mixed"}, OcrTests.OCR_DOUBLE)) {
                check(text(get("/admin.html")).contains("managed-mixed-ocr"), "OCR upload mode");
                status(upload("POST", "ocr.png", png, "image/png"), 201);
                status(upload("POST", "ocr.pdf", pdf, PDF), 201);
                assertDownload("ocr.png", png, "image/png", "ocr.png");
                assertDownload("ocr.pdf", pdf, PDF, "ocr.pdf");
                var textResponse = get("/document/text?name=ocr.pdf");
                status(textResponse, 200);
                check(textResponse.headers().firstValue("X-Extraction-Source").orElseThrow().equals("mixed")
                        && text(textResponse).equals("Campus\n\f\n" + OcrTests.WORDS), "Mixed provenance and page boundary");
                check(names(search("বাংলা পাঠাগার", "phrase")).equals(List.of("ocr.pdf", "ocr.png"))
                        && names(search("Campus বাংলা", "phrase")).isEmpty(), "Expected OCR phrases only");
                status(upload("PUT", "ocr.png", pdf, "image/png"), 400);
                assertDownload("ocr.png", png, "image/png", "ocr.png");
            }
            try (var server = SearchServer.start(new String[] {"--managed-mixed"}, OcrTests.OCR_DOUBLE)) {
                check(names(search("বাংলা পাঠাগার", "phrase")).equals(List.of("ocr.pdf", "ocr.png")), "Restart OCR search");
                status(upload("DELETE", "ocr.png", null, null), 200);
                status(upload("DELETE", "ocr.pdf", null, null), 200);
            }
        });
    }

    private static void assertPageMode(String route, String file, String mode) throws Exception {
        var response = get(route);
        status(response, 200);
        String expected = expectedAsset(file, mode);
        check(expected.contains("data-collection-mode=\"" + mode + "\"")
                && text(response).equals(expected) && !text(response).contains(TOKEN),
                "Wrong server-controlled mode or page bytes for " + file);
        check(header(response, "Content-Type").equals("text/html; charset=utf-8"), "Page content type");
        if (file.equals("admin.html")) {
            check(header(response, "Cache-Control").equals("no-store")
                    && header(response, "X-Content-Type-Options").equals("nosniff")
                    && header(response, "Content-Security-Policy").contains("frame-ancestors 'none'"),
                    "Manager page security headers");
        }
    }

    private static String expectedAsset(String file, String mode) throws IOException {
        String asset = Files.readString(Path.of("web", file), StandardCharsets.UTF_8)
                .replace("data-collection-mode=\"unconfigured\"", "data-collection-mode=\"" + mode + "\"");
        if (!file.equals("admin.html")) { return asset; }
        String limits = mode.equals("managed") ? "1048576,1048576,1048576,1048576" : "1048576,1048576,5242880,1048576";
        return asset.replace("data-upload-limits=\"\"", "data-upload-limits=\"" + limits + "\"");
    }

    private static void overlappingMixedReads(SearchServer.RunningServer server, byte[] original, String canonical)
            throws Exception {
        DocumentStore store = ownedStore(server);
        Field field = afterMoveField();
        Object previous = field.get(store);
        byte[] updated = PdfTextExtractorTests.pdf("fresh mixed content");
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        field.set(store, (DocumentStore.AfterMove) () -> {
            entered.countDown();
            try {
                if (!release.await(10, TimeUnit.SECONDS)) { throw new IOException("Mixed writer gate timed out"); }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException(interrupted);
            }
        });
        var update = CLIENT.sendAsync(build("PUT", ROUTE + "?name=b.PdF", updated, true, PDF),
                HttpResponse.BodyHandlers.ofByteArray());
        try {
            try {
                check(entered.await(5, TimeUnit.SECONDS) && !update.isDone(), "Writer did not pause");
                check(Arrays.equals(Files.readAllBytes(MIXED_ROOT.resolve("b.PdF")), updated), "Move missing while paused");
                assertCanonical("b.PdF", utf8(canonical));
                assertDownload("b.PdF", original, PDF, "b.PdF");
            } finally { release.countDown(); }
            var response = update.get(10, TimeUnit.SECONDS);
            status(response, 200);
            check(text(response).equals("{\"status\":\"replaced\",\"filename\":\"b.PdF\"}"), "Replace schema");
            assertCanonical("b.PdF", utf8("fresh mixed content"));
            assertDownload("b.PdF", updated, PDF, "b.PdF");
        } finally {
            release.countDown();
            field.set(store, previous);
        }
    }

    private static Field afterMoveField() throws ReflectiveOperationException {
        Field field = DocumentStore.class.getDeclaredField("afterMove");
        field.setAccessible(true);
        return field;
    }

    private static HttpResponse<byte[]> upload(String method, String name, byte[] bytes, String type) throws Exception {
        return request(method, ROUTE + "?name=" + encode(name), bytes, true, type);
    }

    private static HttpResponse<byte[]> chunked(String name, String type, byte[] bytes) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(BASE + ROUTE + "?name=" + encode(name)))
                .timeout(Duration.ofSeconds(8)).header("Authorization", "Bearer " + TOKEN)
                .header("Content-Type", type)
                .POST(HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(bytes))).build();
        return CLIENT.send(request, HttpResponse.BodyHandlers.ofByteArray());
    }

    private static void assertCanonical(String name, byte[] bytes) throws Exception {
        var response = get("/document/text?name=" + encode(name));
        status(response, 200);
        check(Arrays.equals(response.body(), bytes), "Canonical bytes for " + name);
        check(header(response, "Content-Length").equals(Integer.toString(bytes.length)), "Canonical byte length");
        check(header(response, "Content-Type").equals("text/plain; charset=utf-8")
                && header(response, "X-Content-Type-Options").equals("nosniff")
                && header(response, "Cache-Control").equals("no-store")
                && header(response, "Content-Disposition").isEmpty(), "Canonical headers");
    }

    private static void assertDownload(String name, byte[] bytes, String type, String fallback) throws Exception {
        var response = get("/document/download?name=" + encode(name));
        status(response, 200);
        check(Arrays.equals(response.body(), bytes), "Original bytes for " + name);
        check(header(response, "Content-Type").equals(type)
                && header(response, "X-Content-Type-Options").equals("nosniff"), "Download headers");
        check(header(response, "Content-Disposition").equals("attachment; filename=\"" + fallback
                + "\"; filename*=UTF-8''" + encode(name)), "Attachment identity");
    }

    private static String header(HttpResponse<byte[]> response, String name) {
        return response.headers().firstValue(name).orElse("");
    }

    private static void overlappingRequests(SearchServer.RunningServer server) throws Exception {
        SearchEngine engine = ownedStore(server).getSearchEngine();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        setProcessor(engine, new TextProcessor() {
            public List<String> tokenize(String text) {
                if (text.equals("parallel updated content")) {
                    entered.countDown();
                    try { if (!release.await(10, TimeUnit.SECONDS)) { throw new AssertionError("Writer gate timed out"); } }
                    catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IllegalStateException(interrupted); }
                }
                return super.tokenize(text);
            }
        });
        var update = CLIENT.sendAsync(build("PUT", ROUTE + "?name=a.txt", utf8("parallel updated content"), true, "text/plain"),
                HttpResponse.BodyHandlers.ofByteArray());
        try {
            try {
                check(entered.await(5, TimeUnit.SECONDS), "Update never reached indexing");
                check(!update.isDone(), "Update already finished");
                // Completing this response before releasing the writer proves actual HTTP overlap.
                check(names(search("renewed", "keyword")).equals(List.of("a.txt")), "Search blocked or candidate leaked");
                check(Arrays.equals(get("/document/view?name=a.txt").body(), utf8("renewed green campus alpha")), "Mixed-generation bytes");
            } finally { release.countDown(); }
            status(update.get(8, TimeUnit.SECONDS), 200);
            check(names(search("parallel", "keyword")).equals(List.of("a.txt")), "Update unpublished");
            check(names(search("renewed", "keyword")).isEmpty(), "Old generation retained");
        } finally { release.countDown(); setProcessor(engine, new TextProcessor()); }
    }

    private static void serializedRequests(SearchServer.RunningServer server) throws Exception {
        DocumentStore store = ownedStore(server);
        SearchEngine engine = store.getSearchEngine();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        setProcessor(engine, new TextProcessor() {
            public List<String> tokenize(String text) {
                if (text.equals("serialized beta")) {
                    entered.countDown();
                    try { if (!release.await(10, TimeUnit.SECONDS)) { throw new AssertionError("Writer gate timed out"); } }
                    catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IllegalStateException(interrupted); }
                }
                return super.tokenize(text);
            }
        });
        var first = CLIENT.sendAsync(build("PUT", ROUTE + "?name=b.txt", utf8("serialized beta"), true, "text/plain"), HttpResponse.BodyHandlers.ofByteArray());
        try {
            check(entered.await(5, TimeUnit.SECONDS), "First writer never reached rebuild");
            var second = CLIENT.sendAsync(build("POST", ROUTE + "?name=serial.txt", utf8("secondwriter"), true, "text/plain"), HttpResponse.BodyHandlers.ofByteArray());
            try {
                boolean blocked = false;
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
                while (!blocked && System.nanoTime() < deadline) {
                    for (var thread : ManagementFactory.getThreadMXBean().dumpAllThreads(false, false)) {
                        if (thread.getThreadState() == Thread.State.BLOCKED && thread.getLockInfo() != null
                                && thread.getLockInfo().getIdentityHashCode() == System.identityHashCode(store)) { blocked = true; }
                    }
                    Thread.yield();
                }
                check(blocked && !second.isDone(), "Second HTTP mutation did not wait on the store");
            } finally { release.countDown(); }
            status(first.get(8, TimeUnit.SECONDS), 200);
            status(second.get(8, TimeUnit.SECONDS), 201);
            check(names(search("serialized AND beta", "boolean")).equals(List.of("b.txt")), "First mutation lost");
            check(names(search("secondwriter", "keyword")).equals(List.of("serial.txt")), "Second mutation lost");
            status(admin("DELETE", "serial.txt", null), 200);
        } finally { release.countDown(); setProcessor(engine, new TextProcessor()); }
    }

    // Reflection is confined to tests: pause/fail the actual rebuild, never a substitute HTTP handler.
    private static DocumentStore ownedStore(SearchServer.RunningServer server) throws Exception {
        Field field = SearchServer.RunningServer.class.getDeclaredField("store");
        field.setAccessible(true);
        return (DocumentStore) field.get(server);
    }
    private static void setProcessor(SearchEngine engine, TextProcessor processor) throws Exception {
        Field field = SearchEngine.class.getDeclaredField("processor");
        field.setAccessible(true);
        field.set(engine, processor);
    }

    private static void assertTopK(String query) throws Exception {
        List<String> all = results(search(query, "keyword"));
        for (int k : new int[] {1, 2, 10}) {
            var response = get("/search?q=" + encode(query) + "&k=" + k);
            status(response, 200);
            check(results(response).equals(all.subList(0, Math.min(k, all.size()))), "Top-K score/order prefix");
        }
    }
    private static List<String> results(HttpResponse<byte[]> response) {
        return Pattern.compile("\\{\"filename\":.*?\\}").matcher(text(response)).results().map(m -> m.group()).toList();
    }
    private static List<String> names(HttpResponse<byte[]> response) {
        status(response, 200);
        return Pattern.compile("\"filename\":\"([^\"]*)\"").matcher(text(response)).results().map(m -> m.group(1)).toList();
    }
    private static HttpResponse<byte[]> search(String query, String mode) throws Exception {
        return get("/search?q=" + encode(query) + "&mode=" + mode);
    }
    private static HttpResponse<byte[]> get(String path) throws Exception { return request("GET", path, null, false, null); }
    private static HttpResponse<byte[]> admin(String method, String name, byte[] body) throws Exception {
        return request(method, ROUTE + "?name=" + encode(name), body, true, "text/plain; charset=utf-8");
    }
    private static HttpRequest build(String method, String path, byte[] body, boolean auth, String type) {
        var builder = HttpRequest.newBuilder(URI.create(BASE + path)).timeout(Duration.ofSeconds(4));
        if (auth) { builder.header("Authorization", "Bearer " + TOKEN); }
        if (type != null) { builder.header("Content-Type", type); }
        return builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(body)).build();
    }
    private static HttpResponse<byte[]> request(String method, String path, byte[] body, boolean auth, String type) throws Exception {
        return CLIENT.send(build(method, path, body, auth, type), HttpResponse.BodyHandlers.ofByteArray());
    }
    private static HttpResponse<byte[]> custom(String method, String path, byte[] body, String... headers) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create(BASE + path)).timeout(Duration.ofSeconds(4));
        for (int i = 0; i < headers.length; i += 2) { builder.header(headers[i], headers[i + 1]); }
        return CLIENT.send(builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofByteArray(body)).build(), HttpResponse.BodyHandlers.ofByteArray());
    }
    private static String raw(String request) throws Exception {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", 8080), 2000);
            socket.setSoTimeout(3000);
            int boundary = request.indexOf("\r\n\r\n");
            String wire = request.substring(0, boundary) + "\r\nConnection: close" + request.substring(boundary);
            socket.getOutputStream().write(wire.getBytes(StandardCharsets.US_ASCII));
            socket.shutdownOutput();
            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        }
    }
    private static String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }
    private static byte[] utf8(String value) { return value.getBytes(StandardCharsets.UTF_8); }
    private static String text(HttpResponse<byte[]> response) { return new String(response.body(), StandardCharsets.UTF_8); }
    private static void status(HttpResponse<byte[]> response, int code) { check(response.statusCode() == code, "Expected HTTP " + code + ", got " + response.statusCode() + ": " + text(response)); }
    private static void check(boolean condition, String message) { if (!condition) { throw new AssertionError(message); } }
    private static void run(String name, Check test) {
        try { test.run(); passed++; System.out.println("PASS: " + name); }
        catch (Exception | AssertionError failure) {
            failed++;
            // Do not print exception objects: HTTP exceptions can include credential-bearing test URIs.
            System.out.println("FAIL: " + name + " (" + failure.getClass().getSimpleName() + ")");
            if (failure instanceof AssertionError) { System.out.println(failure.getMessage()); }
        }
    }
}
