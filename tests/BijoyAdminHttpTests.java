import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

final class BijoyAdminHttpTests {
    private static final String TOKEN = System.getenv("IIT_SEARCH_ADMIN_TOKEN");
    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    private static final String MIME = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";

    public static void main(String[] args) throws Exception {
        try (var server = SearchServer.start(new String[]{"--managed-mixed"})) {
            byte[] input = DocxTextExtractorTests.bijoyManagedFixture("Avwg eB cwo|");
            String route = "/admin/bijoy/discover?name=legacy.docx&operation=add";
            if (send("POST", route, input, MIME, false).statusCode() != 401) { throw new AssertionError("Unauthorized discovery"); }
            if (send("POST", "/admin/bijoy/reservation", new byte[0], MIME, false).statusCode() != 401) { throw new AssertionError("Unauthorized reservation"); }
            if (send("DELETE", "/admin/bijoy/discovery", ("session=" + "0".repeat(64)).getBytes(StandardCharsets.US_ASCII),
                    "application/x-www-form-urlencoded", false).statusCode() != 401) { throw new AssertionError("Unauthorized cancellation"); }
            var abandoned = send("POST", "/admin/bijoy/reservation", new byte[0], MIME, true);
            var abandonedId = Pattern.compile("\\\"operation\\\":\\\"([0-9a-f]{64})\\\"").matcher(abandoned.body());
            if (!abandonedId.find()) { throw new AssertionError("Missing reservation"); }
            byte[] cancel = ("session=" + abandonedId.group(1)).getBytes(StandardCharsets.US_ASCII);
            if (send("DELETE", "/admin/bijoy/discovery", cancel, "application/x-www-form-urlencoded", true).statusCode() != 200
                    || sendDiscovery(route, input, abandonedId.group(1)).statusCode() != 409) {
                throw new AssertionError("Cancelled discovery accepted");
            }
            var reservation = send("POST", "/admin/bijoy/reservation", new byte[0], MIME, true);
            var operation = Pattern.compile("\\\"operation\\\":\\\"([0-9a-f]{64})\\\"").matcher(reservation.body());
            if (reservation.statusCode() != 200 || !operation.find()) { throw new AssertionError("Reservation failed"); }
            var discovery = sendDiscovery(route, input, operation.group(1));
            if (discovery.statusCode() != 200) { throw new AssertionError("Discovery failed " + discovery.statusCode()); }
            var matcher = Pattern.compile("\\\"session\\\":\\\"([0-9a-f]{64})\\\"").matcher(discovery.body());
            if (!matcher.find()) { throw new AssertionError("Missing session ID"); }
            String form = "session=" + matcher.group(1) + "&group=0";
            byte[] selected = form.getBytes(StandardCharsets.US_ASCII);
            String type = "application/x-www-form-urlencoded";
            if (send("POST", "/admin/bijoy/preview", selected, type, false).statusCode() != 401) { throw new AssertionError("Unauthorized preview"); }
            byte[] invalid = ("session=" + matcher.group(1) + "&group=255").getBytes(StandardCharsets.US_ASCII);
            if (send("POST", "/admin/bijoy/preview", invalid, type, true).statusCode() != 400) { throw new AssertionError("Invalid group accepted"); }
            var preview = send("POST", "/admin/bijoy/preview", selected, type, true);
            if (preview.statusCode() != 200 || !preview.body().contains("converted")) { throw new AssertionError("Preview failed"); }
            byte[] canonicalForm = (form + "&view=canonical").getBytes(StandardCharsets.US_ASCII);
            var canonical = send("POST", "/admin/bijoy/preview", canonicalForm, type, true);
            var selection = new DocxBijoySelection.Selection(DocxBijoySelection.discover(input).binding(),
                    DocxBijoySelection.CONVERTER_VERSION, java.util.List.of(0));
            String expected = SearchServer.jsonString(DocxBijoySelection.extract(input, selection));
            if (canonical.statusCode() != 200 || !canonical.body().endsWith(",\"complete\":true,\"text\":" + expected + "}")
                    || send("POST", "/admin/bijoy/preview", canonicalForm, type, false).statusCode() != 401) {
                throw new AssertionError("Canonical preview contract or authentication failed");
            }
            if (send("POST", "/admin/bijoy/commit", selected, type, true).statusCode() != 200) { throw new AssertionError("Commit failed"); }
            if (send("POST", "/admin/bijoy/commit", selected, type, true).statusCode() != 409) { throw new AssertionError("Replay accepted"); }
            if (send("POST", "/admin/bijoy/preview", canonicalForm, type, true).statusCode() != 409) {
                throw new AssertionError("Consumed preview accepted");
            }
            if (send("DELETE", "/admin/bijoy/session", ("session=" + matcher.group(1)).getBytes(StandardCharsets.US_ASCII), type, true).statusCode() != 409) {
                throw new AssertionError("Consumed session cancelled");
            }
            var oversized = send("POST", route, new byte[DocxTextExtractor.MAX_INPUT + 1], MIME, true);
            if (oversized.statusCode() != 413 || oversized.headers().firstValue("X-Bijoy-Candidate-Limit").isPresent()) {
                throw new AssertionError("Oversized upload accepted");
            }
            byte[] longDocument = DocxTextExtractorTests.bijoyManagedFixture("Avwg ".repeat(40));
            var longReservation = send("POST", "/admin/bijoy/reservation", new byte[0], MIME, true);
            var longOperation = Pattern.compile("\\\"operation\\\":\\\"([0-9a-f]{64})\\\"").matcher(longReservation.body());
            if (!longOperation.find()) { throw new AssertionError("Missing reservation"); }
            var longDiscovery = sendDiscovery("/admin/bijoy/discover?name=long.docx&operation=add", longDocument, longOperation.group(1));
            var longSession = Pattern.compile("\\\"session\\\":\\\"([0-9a-f]{64})\\\"").matcher(longDiscovery.body());
            if (!longSession.find() || !longDiscovery.body().contains("\"truncated\":true")) { throw new AssertionError("Discovery truncation missing"); }
            var longPreview = send("POST", "/admin/bijoy/preview",
                    ("session=" + longSession.group(1) + "&group=0").getBytes(StandardCharsets.US_ASCII), type, true);
            if (longPreview.statusCode() != 200 || !longPreview.body().contains("Avwg ".repeat(40))) {
                throw new AssertionError("Preview used truncated discovery text");
            }
            String escaped = SearchServer.jsonString("বাংলা😀\"\n\u0001");
            int filler = (4 * 1024 * 1024) - escaped.getBytes(StandardCharsets.UTF_8).length;
            String exact = escaped.substring(0, escaped.length() - 1) + "a".repeat(filler) + "\"";
            byte[] encoded = AdminDocumentHandler.checkedPreviewBytes(exact);
            if (encoded.length != 4 * 1024 * 1024
                    || !new String(encoded, StandardCharsets.UTF_8).startsWith("\"বাংলা😀\\\"\\n\\u0001")) {
                throw new AssertionError("Preview byte accounting or Unicode changed");
            }
            try {
                AdminDocumentHandler.checkedPreviewBytes(exact.substring(0, exact.length() - 1) + "a\"");
                throw new AssertionError("Oversized serialized preview accepted");
            } catch (java.io.IOException expectedLimit) { }
            System.out.println("Bijoy HTTP: 17 checks passed");
            expectStatus(200, "DELETE", "/admin/bijoy/session", "session=" + longSession.group(1));
            expandedSelection();
            mixedSequentialUploads();
            String duplicateOperation = identifier(send("POST", "/admin/bijoy/reservation", new byte[0], MIME, true), "operation");
            var duplicate = sendDiscovery("/admin/bijoy/discover?name=LEGACY.docx&operation=add", input, duplicateOperation);
            if (duplicate.statusCode() != 409
                    || !duplicate.headers().firstValue("X-Document-Conflict").orElse("").equals("duplicate-filename")) {
                throw new AssertionError("Reviewed duplicate was not rejected before review");
            }
            System.out.println("Reviewed duplicate HTTP: 1 check passed");
            String limitOperation = identifier(send("POST", "/admin/bijoy/reservation", new byte[0], MIME, true), "operation");
            var overGroups = sendDiscovery("/admin/bijoy/discover?name=over.docx&operation=add",
                    DocxTextExtractorTests.bijoyCapacityFixture(513, true), limitOperation);
            if (overGroups.statusCode() != 413
                    || !overGroups.headers().firstValue("X-Bijoy-Candidate-Limit").orElse("").equals("512")) {
                throw new AssertionError("Missing DOCX candidate-limit identification");
            }
            System.out.println("DOCX candidate-limit HTTP: 1 check passed");
        }
        discoveryBudget();
    }

    private static void mixedSequentialUploads() throws Exception {
        String[] filenames = {"queue.txt", "queue.pdf", "queue.docx"};
        String[] words = {"lanternwake", "silverglint", "moonquill"};
        String[] types = {"text/plain; charset=utf-8", "application/pdf", MIME};
        byte[][] documents = {words[0].getBytes(StandardCharsets.UTF_8),
                PdfTextExtractorTests.pdf(words[1]), DocxTextExtractorTests.documentWithText(words[2])};
        for (int i = 0; i < filenames.length; i++) {
            String filename = filenames[i];
            var uploaded = send("POST", "/admin/documents?name=" + filename, documents[i], types[i], true);
            var search = send("GET", "/search?q=" + words[i], new byte[0], types[i], false);
            var download = HttpRequest.newBuilder(URI.create("http://127.0.0.1:8080/document/download?name=" + filename)).GET().build();
            var original = CLIENT.send(download, HttpResponse.BodyHandlers.ofByteArray());
            if (uploaded.statusCode() != 201 || search.statusCode() != 200 || !search.body().contains(filename)
                    || original.statusCode() != 200 || !java.util.Arrays.equals(documents[i], original.body())) {
                throw new AssertionError("Sequential upload, immediate retrieval or original integrity failed: " + filename);
            }
        }
        System.out.println("Mixed sequential upload, retrieval and original integrity HTTP: 3 checks passed");
    }

    private static void expandedSelection() throws Exception {
        var reserve = send("POST", "/admin/bijoy/reservation", new byte[0], MIME, true);
        String operation = identifier(reserve, "operation");
        byte[] document = DocxTextExtractorTests.bijoyCapacityFixture(512, true);
        var found = sendDiscovery("/admin/bijoy/discover?name=expanded.docx&operation=add", document, operation);
        String session = identifier(found, "session");
        if (!found.body().contains("\"id\":511,")) { throw new AssertionError("Missing last group"); }
        String form = "session=" + session;
        for (String invalid : new String[]{"&group=512", "&group=511&group=511", "&group=511&group=0",
                "&group=051", "&group=1000", "&group=0".repeat(513)}) {
            expectStatus(400, "POST", "/admin/bijoy/preview", form + "&view=canonical" + invalid);
        }
        expectStatus(413, "POST", "/admin/bijoy/preview", form + "&view=canonical" + "&group=0".repeat(2_100));
        String partial = form + "&group=0&group=511";
        var preview = expectStatus(200, "POST", "/admin/bijoy/preview", partial + "&view=canonical");
        var discovery = DocxBijoySelection.discover(document);
        var selection = new DocxBijoySelection.Selection(discovery.binding(), DocxBijoySelection.CONVERTER_VERSION,
                java.util.List.of(0, 511));
        String expected = SearchServer.jsonString(DocxBijoySelection.extract(document, selection));
        if (!preview.body().endsWith(",\"complete\":true,\"text\":" + expected + "}")) {
            throw new AssertionError("Partial selection at group 511 differs");
        }
        expectStatus(200, "DELETE", "/admin/bijoy/session", form);
        expectStatus(409, "POST", "/admin/bijoy/preview", partial + "&view=canonical");
        System.out.println("Expanded HTTP selection, form budget and cancellation passed");
    }

    private static String identifier(HttpResponse<String> response, String field) {
        var match = Pattern.compile("\"" + field + "\":\"([0-9a-f]{64})\"").matcher(response.body());
        if (response.statusCode() != 200 || !match.find()) { throw new AssertionError(response.body()); }
        return match.group(1);
    }

    private static HttpResponse<String> expectStatus(int expected, String method, String path, String form) throws Exception {
        var response = send(method, path, form.getBytes(StandardCharsets.US_ASCII),
                "application/x-www-form-urlencoded", true);
        if (response.statusCode() != expected) { throw new AssertionError(expected + " expected: " + response.body()); }
        return response;
    }

    private static void discoveryBudget() throws Exception {
        String id = "a".repeat(64);
        String boundary = "a".repeat(63) + "\ud83d\ude00";
        var discovery = new BijoyAdminSession.Discovery(id, "DOCX", java.util.List.of(boundary, boundary + "b"));
        String json = new String(AdminDocumentHandler.discoveryBytes(discovery), StandardCharsets.UTF_8);
        for (boolean truncated : new boolean[]{false, true}) {
            if (!json.contains("\"text\":" + SearchServer.jsonString(boundary) + ",\"truncated\":" + truncated)) {
                throw new AssertionError("Excerpt split or truncation flag incorrect");
            }
        }
        String maxEscape = "\u0001".repeat(65);
        byte[] worst = AdminDocumentHandler.discoveryBytes(new BijoyAdminSession.Discovery(id, "DOCX",
                java.util.Collections.nCopies(512, maxEscape)));
        if (worst.length >= 262_144) { throw new AssertionError("512 excerpts exceed the discovery budget"); }
        try {
            AdminDocumentHandler.discoveryBytes(new BijoyAdminSession.Discovery(id, "DOCX",
                    java.util.Collections.nCopies(700, maxEscape)));
            throw new AssertionError("Oversized discovery response accepted");
        } catch (java.io.IOException expectedLimit) { }
        System.out.println("Discovery serialization passed Unicode and cap checks, worst-case legal shape: " + worst.length + " bytes");
    }

    private static HttpResponse<String> sendDiscovery(String path, byte[] body, String operation) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:8080" + path))
                .header("Authorization", "Bearer " + TOKEN).header("Content-Type", MIME)
                .header("X-Bijoy-Operation", operation).POST(HttpRequest.BodyPublishers.ofByteArray(body));
        return CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static HttpResponse<String> send(String method, String path, byte[] body, String type, boolean auth) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:8080" + path))
                .header("Content-Type", type).method(method, HttpRequest.BodyPublishers.ofByteArray(body));
        if (auth) { request.header("Authorization", "Bearer " + TOKEN); }
        return CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }
}
