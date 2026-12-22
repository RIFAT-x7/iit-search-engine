import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/** Disposable fixtures and a local startup probe for the student acceptance launcher. */
final class IngestionQueueAcceptance {
    public static void main(String[] args) throws Exception {
        if (args[0].equals("--smoke")) {
            try (var server = SearchServer.start(new String[]{"--managed-bijoy-doc"});
                 var client = HttpClient.newHttpClient()) {
                for (String route : new String[]{"/health", "/admin.html", "/admin.js"}) {
                    var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:8080" + route))
                            .timeout(Duration.ofSeconds(5)).GET().build();
                    var response = client.send(request, HttpResponse.BodyHandlers.ofString());
                    if (response.statusCode() != 200 || route.equals("/admin.html")
                            && (!response.body().contains("type=\"file\" multiple")
                                || !response.body().contains("managed-bijoy-doc"))) {
                        throw new IllegalStateException("Acceptance startup failed on " + route);
                    }
                }
            }
            System.out.println("Acceptance startup and page/asset smoke: 3 checks passed");
            return;
        }
        Path root = Files.createDirectory(Path.of(args[0]));
        Path batch = Files.createDirectory(root.resolve("batch-20"));
        for (int i = 1; i <= 18; i++) {
            Files.writeString(batch.resolve("notice-" + i + ".txt"), "Harbor meeting notice for acceptance case " + i);
        }
        Files.write(batch.resolve("harbor-map.pdf"), PdfTextExtractorTests.pdf("Harbor map lanternwake"));
        Files.write(batch.resolve("meeting-agenda.docx"), DocxTextExtractorTests.documentWithText("Meeting moonquill"));
        Path review = Files.createDirectory(root.resolve("review"));
        Files.write(review.resolve("pure-bijoy.docx"), DocxTextExtractorTests.bijoyCapacityFixture(19, false));
        Files.write(review.resolve("mixed-bijoy.docx"), DocxTextExtractorTests.bijoyCapacityFixture(128, true));
        Files.writeString(review.resolve("after-review.txt"), "Queue continuation silverglint");
        Path rejected = Files.createDirectory(root.resolve("rejected"));
        Files.copy(batch.resolve("notice-1.txt"), rejected.resolve("notice-1.txt"));
        Files.writeString(rejected.resolve("invalid.pdf"), "Not a PDF");
        Files.writeString(rejected.resolve("unsupported.csv"), "Not an accepted format");
        Files.write(rejected.resolve("oversized.txt"), new byte[1_048_577]);
        Files.write(rejected.resolve("over-candidates.docx"), DocxTextExtractorTests.bijoyCapacityFixture(513, true));
        Files.writeString(rejected.resolve("recovery.txt"), "Queue continued after a file rejection");
    }
}
