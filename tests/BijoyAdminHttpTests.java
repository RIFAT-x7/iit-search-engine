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
            if (send("POST", route, new byte[1_048_577], MIME, true).statusCode() != 413) {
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
        }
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
