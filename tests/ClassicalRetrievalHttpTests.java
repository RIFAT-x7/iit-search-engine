import java.net.InetSocketAddress;
import java.net.ServerSocket;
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

/** Runs on an owned, disposable copy of the bilingual collection. */
final class ClassicalRetrievalHttpTests {
    private static int passed;

    public static void main(String[] args) throws Exception {
        try (var server = SearchServer.start(new String[0]); var client = HttpClient.newHttpClient()) {
            String fuzzy = get(client, search("fuzzy", "harbor"), 200);
            check(fuzzy.equals("{\"query\":\"harbor\",\"mode\":\"fuzzy\",\"results\":["
                    + "{\"filename\":\"01-harbor.txt\",\"score\":1000,\"matchedTerms\":[\"harbor\"]},"
                    + "{\"filename\":\"02-harbour.txt\",\"score\":2,\"matchedTerms\":[\"harbour\"]},"
                    + "{\"filename\":\"05-barbor.txt\",\"score\":2,\"matchedTerms\":[\"barbor\"]}]}"),
                    "Fuzzy response carries ordered filenames, scores and original normalized terms");
            String prefix = get(client, search("prefix", "harbor"), 200);
            String substring = get(client, search("substring", "harbor"), 200);
            check(!prefix.contains("seaharbor") && substring.contains("04-seaharbor.txt")
                    && substring.indexOf("04-seaharbor.txt") < substring.indexOf("03-harborlight.txt"), "Prefix versus substring HTTP ranking");
            for (String mode : new String[]{"fuzzy", "prefix", "substring"}) {
                String top = get(client, search(mode, "harbor") + "&k=1", 200);
                check(top.equals("{\"query\":\"harbor\",\"mode\":\"" + mode
                        + "\",\"results\":[{\"filename\":\"01-harbor.txt\",\"score\":1000,\"matchedTerms\":[\"harbor\"]}]}"),
                        mode + " Top-K preserves result data");
            }
            String mixed = get(client, search("fuzzy", "Harbr, মানচিতর!"), 200);
            check(mixed.contains("\"matchedTerms\":[\"harbor\",\"মানচিত্র\"]") && !mixed.contains("02-harbour"), "HTTP bilingual conjunction and punctuation");
            check(get(client, search("fuzzy", "CAFÉ"), 200).contains("\"matchedTerms\":[\"café\"]"), "HTTP uses normalized terms");
            check(get(client, search("fuzzy", "zzz"), 200).endsWith("\"results\":[]}"), "HTTP zero hits");
            check(get(client, search("substring", "ha"), 400).contains("at least 3"), "HTTP short query guidance");
            check(get(client, search("fuzzy", "a".repeat(513)), 400).contains("512"), "HTTP raw query bound");
            check(get(client, search("prefix", "budget") + "&k=1", 400).contains("64 indexed terms"), "HTTP Top-K cannot bypass expansion limit");
            check(get(client, search("prefix", "harbor") + "&k=0", 400).contains("decimal integer"), "HTTP invalid K");
            check(get(client, search("phrase", "harbor") + "&k=1", 400).contains("k is supported only in keyword mode"), "Phrase K still rejected");
            check(get(client, "/search?q=harbr", 200).equals("{\"query\":\"harbr\",\"results\":[]}"), "Default HTTP response stays exact");
            check(get(client, "/", 200).contains("value=\"substring\"") && get(client, "/admin.html", 404).isEmpty(), "Read-only launcher serves new modes with no administration");
            byte[] original = Files.readAllBytes(Path.of("data/01-harbor.txt"));
            check(Arrays.equals(original, request(client, "/document/download?name=01-harbor.txt", 200).body())
                    && Arrays.equals(original, request(client, "/document/text?name=01-harbor.txt", 200).body()),
                    "Download and canonical text retain the indexed original");
        }
        try (var socket = new ServerSocket()) {
            socket.bind(new InetSocketAddress("127.0.0.1", 8080));
            check(socket.isBound(), "The owned server releases loopback port 8080");
        }
        System.out.printf("Classical HTTP: total passed: %d; total failed: 0%n", passed);
    }

    private static String search(String mode, String query) {
        return "/search?mode=" + mode + "&q=" + URLEncoder.encode(query, StandardCharsets.UTF_8);
    }

    private static String get(HttpClient client, String path, int status) throws Exception {
        return new String(request(client, path, status).body(), StandardCharsets.UTF_8);
    }

    private static HttpResponse<byte[]> request(HttpClient client, String path, int status) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:8080" + path))
                .timeout(Duration.ofSeconds(5)).build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() != status) { throw new AssertionError(path + " returned " + response.statusCode()); }
        return response;
    }

    private static void check(boolean condition, String message) {
        if (!condition) { throw new AssertionError(message); }
        passed++;
        System.out.println("PASS: " + message);
    }
}
