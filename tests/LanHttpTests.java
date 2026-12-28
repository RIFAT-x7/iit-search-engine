import java.io.IOException;
import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;

/** Run on an explicitly selected local private address, in an owned fixture working directory. */
final class LanHttpTests {
    private static final String LOCAL = "http://127.0.0.1:8080";
    private static final String ADMIN = "/admin/documents";
    private static final Path COLLECTION = Path.of("data", "lan-demo");
    private static final String TOKEN = System.getenv("IIT_SEARCH_ADMIN_TOKEN");
    private static final Duration TIMEOUT = Duration.ofSeconds(4);
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    private static int passed;

    public static void main(String[] args) throws Exception {
        if (args.length != 1 || Files.exists(COLLECTION)) {
            throw new IllegalArgumentException("Supply a private IPv4 address and run from a fresh fixture directory.");
        }
        AdminDocumentHandler.validateToken(TOKEN);
        InetAddress address = InetAddress.getByName(args[0]);
        int port;
        try (ServerSocket reserve = new ServerSocket()) {
            reserve.bind(new InetSocketAddress(address, 0));
            port = reserve.getLocalPort();
        }
        String[] launch = {"--managed-lan", args[0], String.valueOf(port)};
        String lan = "http://" + args[0] + ":" + port;

        for (String invalid : List.of("0.0.0.0", "127.0.0.1", "::1", "localhost",
                "8.8.8.8", "100.64.1.2", "169.254.1.2", "192.168.001.1", "10.1.2.999")) {
            rejects(() -> SearchServer.start(new String[] {"--managed-lan", invalid, launch[2]}));
        }
        check("Invalid, wildcard, loopback, overlay and non-private addresses rejected", !Files.exists(COLLECTION));
        for (String invalid : List.of("0", "80", "8080", "65536", "1234567", "+8081", "08081")) {
            rejects(() -> SearchServer.start(new String[] {"--managed-lan", args[0], invalid}));
        }
        rejects(() -> SearchServer.start(new String[] {"--managed-lan", args[0]}));
        check("Invalid ports and missing arguments rejected before storage opens", !Files.exists(COLLECTION));

        // Hold only this test's socket. Failed server startup must leave it owned by this test.
        try (ServerSocket blocker = new ServerSocket()) {
            blocker.bind(new InetSocketAddress(address, port));
            try (var unexpected = SearchServer.start(launch)) {
                throw new AssertionError("LAN bind conflict accepted");
            } catch (BindException expected) {
                check("LAN bind conflict leaves existing listener intact", blocker.isBound() && !blocker.isClosed());
                check("LAN bind conflict releases the partial loopback setup", canBind(InetAddress.getLoopbackAddress(), 8080));
            }
        }

        byte[] txt = "Harbor lantern copperleaf".getBytes(StandardCharsets.UTF_8);
        String pdfText = "Harbor lantern glasswake";
        byte[] pdf = PdfTextExtractorTests.pdf(pdfText);
        String docxText = "Lantern harbor moonquill";
        byte[] docx = DocxTextExtractorTests.documentWithText(docxText);
        byte[] replacement = PdfTextExtractorTests.pdf("Harbor lantern silverwake");
        byte[] bilingualReplacement = "\u09a8\u09a4\u09c1\u09a8 harbor \u09a1\u09bc".getBytes(StandardCharsets.UTF_8);
        try (var server = SearchServer.start(launch, OcrTests.OCR_DOUBLE)) {
            check("Separate route modes on both listeners",
                    text(get(LOCAL, "/")).contains("data-collection-mode=\"lan-admin-ocr\"")
                            && text(get(lan, "/")).contains("data-collection-mode=\"lan-read\""));
            check("LAN serves health and public reader assets", text(get(lan, "/health")).equals("OK")
                    && get(lan, "/reader.html").statusCode() == 200 && get(lan, "/highlight.js").statusCode() == 200);
            check("LAN admin HTML, JavaScript and CSS unavailable",
                    List.of("/admin.html", "/admin.js", "/admin.css").stream().allMatch(p -> hasStatus(lan, p, 404)));
            check("Loopback administration still needs a token and correct origin",
                    get(LOCAL, ADMIN).statusCode() == 401
                            && call(LOCAL, ADMIN, "GET", null, null, TOKEN, lan).statusCode() == 403
                            && call(LOCAL, ADMIN, "GET", null, null, TOKEN, LOCAL).statusCode() == 200);
            check("LAN rejects mismatched and duplicate Host headers",
                    rawStatus(address, port, "Host: 127.0.0.1:8080\r\n") == 403
                            && rawStatus(address, port, "Host: " + args[0] + ":" + port + "\r\nHost: other.example\r\n") >= 400);
            var origin = call(lan, "/health", "GET", null, null, null, LOCAL);
            check("LAN rejects foreign Origin, accepts exact origin and grants no CORS access",
                    origin.statusCode() == 403 && origin.headers().firstValue("Access-Control-Allow-Origin").isEmpty()
                            && call(lan, "/health", "GET", null, null, null, lan).statusCode() == 200);
            check("LAN denies all administrative methods even with a valid local token",
                    denyAdmin(lan, txt));
            for (String route : List.of("/admin/bijoy/discover?name=x.docx&operation=add",
                    "/admin/bijoy/reservation", "/admin/bijoy/discovery",
                    "/admin/bijoy/preview", "/admin/bijoy/commit", "/admin/bijoy/session")) {
                for (String method : List.of("GET", "POST", "PUT", "DELETE")) {
                    int status = call(lan, route, method, null, null, TOKEN, lan).statusCode();
                    if (status != 404) { throw new AssertionError("LAN exposed administrative route " + route); }
                }
            }
            check("LAN denies every Bijoy administrative route and method", true);
            check("LAN denies organization mutations and dashboards, with public category choices only",
                    call(lan, "/admin/organization", "POST", null, null, TOKEN, lan).statusCode() == 404
                            && call(lan, ADMIN + "?organization=1", "GET", null, null, TOKEN, lan).statusCode() == 404
                            && text(get(lan, "/categories")).contains("Uncategorized")
                            && !text(get(lan, "/categories")).contains("\"count\""));
            check("LAN public resources are GET-only",
                    call(lan, "/search?q=lantern", "POST", txt, "text/plain", null, null).statusCode() == 405);
            byte[] png = OcrTests.image("png", 30, 30);
            String ocrQuery = java.net.URLEncoder.encode("বাংলা পাঠাগার", StandardCharsets.UTF_8);
            check("LAN reads OCR text, provenance and original bytes with administration restricted to loopback",
                    write("POST", "scan.png", png, DocumentFormat.PNG) == 201
                            && text(get(lan, "/search?mode=phrase&q=" + ocrQuery)).contains("scan.png")
                            && get(lan, "/document/text?name=scan.png").headers()
                                    .firstValue("X-Extraction-Source").orElseThrow().equals("ocr")
                            && download(lan, "scan.png", png, DocumentFormat.PNG)
                            && call(lan, ADMIN + "?name=scan.png", "DELETE", null, null, TOKEN, lan).statusCode() == 404);
            check("Local uploads admit all three original formats",
                    write("POST", "notice.txt", txt, DocumentFormat.TXT) == 201
                            && write("POST", "map.pdf", pdf, DocumentFormat.PDF) == 201
                            && write("POST", "notes.docx", docx, DocumentFormat.DOCX) == 201);
            byte[] bilingual = "\u09ac\u09be\u0982\u09b2\u09be harbor \u09a1\u09bc".getBytes(StandardCharsets.UTF_8);
            check("Local bilingual upload becomes searchable through both listeners",
                    write("POST", "unicode.txt", bilingual, DocumentFormat.TXT) == 201
                            && text(get(lan, "/search?q=%E0%A7%9C")).contains("unicode.txt")
                            && text(get(lan, "/search?q=%E0%A7%9C")).equals(text(get(LOCAL, "/search?q=%E0%A7%9C")))
                            && Arrays.equals(get(lan, "/document/download?name=unicode.txt").body(), bilingual));
            String fuzzyQuery = "/search?mode=fuzzy&q=harbr+"
                    + java.net.URLEncoder.encode("বাংরা", StandardCharsets.UTF_8);
            String fuzzy = text(get(lan, fuzzyQuery));
            check("LAN bilingual fuzzy is identical to loopback and carries indexed matched terms",
                    fuzzy.equals(text(get(LOCAL, fuzzyQuery))) && fuzzy.contains("unicode.txt")
                            && fuzzy.contains("\"matchedTerms\":[\"harbor\",\"বাংলা\"]"));
            check("LAN supports prefix and substring with the same bounded ranked API",
                    text(get(lan, "/search?mode=prefix&q=lant&k=1")).contains("\"matchedTerms\":[\"lantern\"]")
                            && text(get(lan, "/search?mode=prefix&q=tern")).endsWith("\"results\":[]}")
                            && text(get(lan, "/search?mode=substring&q=tern")).contains("\"matchedTerms\":[\"lantern\"]")
                            && get(lan, "/search?mode=prefix&q=la").statusCode() == 400);
            check("Bilingual replacement publishes new index and original to both listeners",
                    write("PUT", "unicode.txt", bilingualReplacement, DocumentFormat.TXT) == 200
                            && text(get(lan, "/search?q=%E0%A6%A8%E0%A6%A4%E0%A7%81%E0%A6%A8")).contains("unicode.txt")
                            && !text(get(lan, "/search?q=%E0%A6%AC%E0%A6%BE%E0%A6%82%E0%A6%B2%E0%A6%BE")).contains("unicode.txt")
                            && Arrays.equals(get(lan, "/document/download?name=unicode.txt").body(), bilingualReplacement));
            check("LAN approximate retrieval observes replacement without stale vocabulary",
                    text(get(lan, fuzzyQuery)).endsWith("\"results\":[]}")
                            && text(get(lan, "/search?mode=prefix&q=" + java.net.URLEncoder.encode("নতুন", StandardCharsets.UTF_8)))
                                    .contains("unicode.txt"));
            String results = text(get(lan, "/search?q=lantern"));
            check("LAN search reflects the same published index as loopback",
                    results.equals(text(get(LOCAL, "/search?q=lantern")))
                            && results.contains("notice.txt") && results.contains("map.pdf") && results.contains("notes.docx"));
            check("LAN phrase and Top-K routes use the shared mixed index",
                    text(get(lan, "/search?mode=phrase&q=harbor+lantern")).contains("map.pdf")
                            && !text(get(lan, "/search?mode=phrase&q=harbor+lantern")).contains("notes.docx")
                            && text(get(lan, "/search?q=lantern&k=1")).contains("map.pdf")
                            && !text(get(lan, "/search?q=lantern&k=1")).contains("notice.txt"));
            check("LAN canonical reader text and TXT raw access",
                    text(get(lan, "/document/text?name=map.pdf")).equals(pdfText)
                            && text(get(lan, "/document/text?name=notes.docx")).equals(docxText)
                            && Arrays.equals(get(lan, "/document/view?name=notice.txt").body(), txt));
            check("LAN download retains exact bytes and controlled MIME across formats",
                    download(lan, "notice.txt", txt, DocumentFormat.TXT)
                            && download(lan, "map.pdf", pdf, DocumentFormat.PDF)
                            && download(lan, "notes.docx", docx, DocumentFormat.DOCX));
            check("Local replacement publishes new content and original immediately to LAN",
                    write("PUT", "map.pdf", replacement, DocumentFormat.PDF) == 200
                            && text(get(lan, "/search?q=silverwake")).contains("map.pdf")
                            && !text(get(lan, "/search?q=glasswake")).contains("map.pdf")
                            && download(lan, "map.pdf", replacement, DocumentFormat.PDF));
            check("Local deletion immediately removes the LAN result and original",
                    call(LOCAL, ADMIN + "?name=notes.docx", "DELETE", null, null, TOKEN, LOCAL).statusCode() == 200
                            && get(lan, "/document/download?name=notes.docx").statusCode() == 404
                            && !text(get(lan, "/search?q=moonquill")).contains("notes.docx"));
        }
        check("Closing the owned server releases both listeners",
                canBind(InetAddress.getLoopbackAddress(), 8080) && canBind(address, port));

        try (var server = SearchServer.start(launch, OcrTests.OCR_DOUBLE)) {
            check("Restart indexes retained originals and leaves deleted document absent",
                    text(get(lan, "/search?q=silverwake")).contains("map.pdf")
                            && download(lan, "map.pdf", replacement, DocumentFormat.PDF)
                            && get(lan, "/document/download?name=notes.docx").statusCode() == 404);
            check("Restart rebuilds bilingual replacement and preserves exact bytes",
                    text(get(lan, "/search?q=%E0%A6%A8%E0%A6%A4%E0%A7%81%E0%A6%A8")).contains("unicode.txt")
                            && Arrays.equals(get(lan, "/document/download?name=unicode.txt").body(), bilingualReplacement));
        }
        check("Restarted server releases both owned listeners",
                canBind(InetAddress.getLoopbackAddress(), 8080) && canBind(address, port));
        System.out.println("LAN focused: total passed: " + passed + "; total failed: 0");
    }

    private static boolean denyAdmin(String lan, byte[] txt) throws Exception {
        for (String method : List.of("GET", "POST", "PUT", "DELETE")) {
            String path = method.equals("GET") ? ADMIN : ADMIN + "?name=remote.txt";
            byte[] body = List.of("POST", "PUT").contains(method) ? txt : null;
            if (call(lan, path, method, body, "text/plain", TOKEN, lan).statusCode() != 404) { return false; }
        }
        return !Files.exists(COLLECTION.resolve("remote.txt"));
    }

    private static boolean hasStatus(String base, String path, int status) {
        try { return get(base, path).statusCode() == status; }
        catch (Exception failure) { throw new AssertionError(failure); }
    }

    private static boolean download(String lan, String name, byte[] bytes, DocumentFormat format) throws Exception {
        var response = get(lan, "/document/download?name=" + name);
        return response.statusCode() == 200 && Arrays.equals(response.body(), bytes)
                && response.headers().firstValue("Content-Type").orElse("").equals(format.originalMediaType())
                && response.headers().firstValue("Content-Disposition").orElse("").startsWith("attachment;");
    }

    private static int write(String method, String name, byte[] bytes, DocumentFormat format) throws Exception {
        return call(LOCAL, ADMIN + "?name=" + name, method, bytes, format.originalMediaType(), TOKEN, LOCAL).statusCode();
    }

    private static HttpResponse<byte[]> get(String root, String path) throws Exception {
        return call(root, path, "GET", null, null, null, null);
    }

    private static HttpResponse<byte[]> call(String root, String path, String method, byte[] body,
                                             String type, String token, String origin) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(root + path)).timeout(TIMEOUT)
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(body));
        if (type != null) { request.header("Content-Type", type); }
        if (token != null) { request.header("Authorization", "Bearer " + token); }
        if (origin != null) { request.header("Origin", origin); }
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static int rawStatus(InetAddress addr, int port, String headers) throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(addr, port), 4000);
            socket.setSoTimeout(4000);
            socket.getOutputStream().write(("GET /health HTTP/1.1\r\n" + headers + "Connection: close\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            String line = new String(socket.getInputStream().readAllBytes(), StandardCharsets.US_ASCII).lines().findFirst().orElse("");
            return Integer.parseInt(line.split(" ")[1]);
        }
    }

    private static boolean canBind(InetAddress address, int port) throws IOException {
        try (ServerSocket socket = new ServerSocket()) {
            socket.bind(new InetSocketAddress(address, port));
            return true;
        } catch (BindException occupied) {
            return false;
        }
    }

    private static String text(HttpResponse<byte[]> response) {
        return new String(response.body(), StandardCharsets.UTF_8);
    }

    private static void rejects(Startup startup) throws IOException {
        try (var unexpected = startup.run()) {
            throw new AssertionError("Invalid LAN configuration accepted");
        } catch (IllegalArgumentException expected) {
            // Validation must happen before binding or creating a collection.
        }
    }

    private static void check(String label, boolean condition) {
        if (!condition) { throw new AssertionError(label); }
        passed++;
        System.out.println("PASS: " + label);
    }

    @FunctionalInterface
    private interface Startup {
        SearchServer.RunningServer run() throws IOException;
    }
}
