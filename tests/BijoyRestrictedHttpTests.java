import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

final class BijoyRestrictedHttpTests {
    public static void main(String[] args) throws Exception {
        byte[] document = Files.readAllBytes(Path.of(args[0]));
        String token = System.getenv("IIT_SEARCH_ADMIN_TOKEN");
        var client = HttpClient.newHttpClient();
        try (var server = SearchServer.start(new String[]{"--managed-bijoy-doc"})) {
            var reserve = HttpRequest.newBuilder(URI.create("http://127.0.0.1:8080/admin/bijoy/reservation"))
                    .header("Authorization", "Bearer " + token).POST(HttpRequest.BodyPublishers.noBody()).build();
            var reservation = client.send(reserve, HttpResponse.BodyHandlers.ofString());
            var operation = Pattern.compile("\\\"operation\\\":\\\"([0-9a-f]{64})\\\"").matcher(reservation.body());
            if (reservation.statusCode() != 200 || !operation.find()) { throw new AssertionError("Reservation failed"); }
            var discover = HttpRequest.newBuilder(URI.create("http://127.0.0.1:8080/admin/bijoy/discover?name=legacy.doc&operation=add"))
                    .header("Authorization", "Bearer " + token).header("Content-Type", "application/msword")
                    .header("X-Bijoy-Operation", operation.group(1))
                    .POST(HttpRequest.BodyPublishers.ofByteArray(document)).build();
            var found = client.send(discover, HttpResponse.BodyHandlers.ofString());
            if (found.statusCode() != 200) { throw new AssertionError("DOC discovery failed: " + found.statusCode()); }
            var match = Pattern.compile("\\\"session\\\":\\\"([0-9a-f]{64})\\\"").matcher(found.body());
            if (!match.find()) { throw new AssertionError("Missing session"); }
            String form = "session=" + match.group(1) + "&group=1";
            for (String action : new String[]{"preview", "commit"}) {
                var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:8080/admin/bijoy/" + action))
                        .header("Authorization", "Bearer " + token).header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(form)).build();
                if (client.send(request, HttpResponse.BodyHandlers.ofString()).statusCode() != 200) {
                    throw new AssertionError("DOC " + action + " failed");
                }
            }
            var download = HttpRequest.newBuilder(URI.create("http://127.0.0.1:8080/document/download?name=legacy.doc")).GET().build();
            if (!java.util.Arrays.equals(document, client.send(download, HttpResponse.BodyHandlers.ofByteArray()).body())) {
                throw new AssertionError("DOC original changed");
            }
            System.out.println("Restricted DOC HTTP: 4 checks passed");
        }
    }
}
