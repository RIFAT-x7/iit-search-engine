import edu.du.iit.spl1.docworker.protocol.BijoyRequest;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;

final class Phase7fCapacityTests {
    private static final String TOKEN = System.getenv("IIT_SEARCH_ADMIN_TOKEN");
    private static final String DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
    private static final String DOC = "application/msword";
    private static final String FORM = "application/x-www-form-urlencoded";
    private static final String ORIGINAL = "capacity.docx";
    private static int passed;

    public static void main(String[] args) throws Exception {
        if (args.length != 0 && args[0].equals("fixtures")) {
            writeFixtures(Path.of(args[1]));
            return;
        }
        try (var client = HttpClient.newHttpClient()) {
            if (args.length == 0) { mixed(client); }
            else { legacy(client, Path.of(args[0])); }
        }
        for (var pool : java.lang.management.ManagementFactory.getMemoryPoolMXBeans()) {
            if (pool.getType() == java.lang.management.MemoryType.HEAP) {
                System.out.println(pool.getName() + " peak used bytes=" + pool.getPeakUsage().getUsed());
            }
        }
        System.out.println("Capacity focused: total passed: " + passed + "; total failed: 0; total skipped: 0");
    }

    private static void mixed(HttpClient client) throws Exception {
        byte[] exact = DocxTextExtractorTests.largeStoredFixture(DocxTextExtractor.MAX_INPUT, "harborquill \u09ac\u09be\u0982\u09b2\u09be");
        byte[] revised = DocxTextExtractorTests.largeStoredFixture(DocxTextExtractor.MAX_INPUT, "lanternwake");
        try (var server = SearchServer.start(new String[]{"--managed-mixed"})) {
            var page = send(client, "GET", "/admin.html", "", new byte[0]);
            check(new String(page.body()).contains("data-upload-limits=\"1048576,1048576,5242880,1048576\""), "served format limits");
            long start = System.nanoTime();
            String operation = id(send(client, "POST", "/admin/bijoy/reservation", "", new byte[0]), "operation");
            var discovery = request(client, "POST", "/admin/bijoy/discover?name=" + ORIGINAL + "&operation=add",
                    DOCX, exact, operation, false);
            String session = id(discovery, "session");
            check(new String(discovery.body()).contains("\"groups\":[]"), "ordinary fixture review");
            check(send(client, "POST", "/admin/bijoy/preview", FORM, ("session=" + session + "&view=canonical").getBytes())
                    .statusCode() == 200, "large canonical preview");
            check(send(client, "POST", "/admin/bijoy/commit", FORM, ("session=" + session).getBytes()).statusCode() == 200,
                    "large review commit");
            measure("DOCX 5 MiB discovery + preview + commit", exact, "harborquill \u09ac\u09be\u0982\u09b2\u09be", start);
            verify(client, exact, "harborquill");
            byte[] over = DocxTextExtractorTests.largeStoredFixture(DocxTextExtractor.MAX_INPUT + 1, "overbound");
            check(request(client, "PUT", "/admin/documents?name=" + ORIGINAL, DOCX, over, null, true).statusCode() == 413,
                    "streamed replacement rejected one byte above cap");
            verify(client, exact, "harborquill");
            start = System.nanoTime();
            check(send(client, "PUT", "/admin/documents?name=" + ORIGINAL, DOCX, revised).statusCode() == 200, "replacement");
            measure("DOCX 5 MiB replace", revised, "lanternwake", start);
            verify(client, revised, "lanternwake");
            for (int mib : List.of(5, 10, 20)) {
                int bytes = mib * 1024 * 1024;
                if (mib != 5) {
                    rejected(client, "sample.docx", DOCX, DocxTextExtractorTests.largeStoredFixture(bytes, "notpublished"));
                }
                rejected(client, "sample.pdf", "application/pdf", Arrays.copyOf(PdfTextExtractorTests.paddedPdf(bytes - 4096), bytes));
                byte[] txt = new byte[bytes];
                Arrays.fill(txt, (byte) ' ');
                txt[0] = 'x';
                rejected(client, "sample.txt", "text/plain", txt);
            }
        }
        try (var server = SearchServer.start(new String[]{"--managed-mixed"})) {
            verify(client, revised, "lanternwake");
            check(send(client, "DELETE", "/admin/documents?name=" + ORIGINAL, "", new byte[0]).statusCode() == 200, "delete");
        }
    }

    private static void legacy(HttpClient client, Path fixture) throws Exception {
        byte[] original = Files.readAllBytes(fixture);
        byte[] enlarged;
        var wordStreams = new java.util.HashMap<String, byte[]>();
        try (var fs = new POIFSFileSystem(new ByteArrayInputStream(original));
             var out = new ByteArrayOutputStream()) {
            for (String name : List.of("WordDocument", "0Table", "1Table")) {
                if (fs.getRoot().hasEntry(name)) {
                    try (var stream = fs.getRoot().createDocumentInputStream(name)) { wordStreams.put(name, stream.readAllBytes()); }
                }
            }
            byte[] existing = new byte[0];
            if (fs.getRoot().hasEntry("Data")) {
                try (var stream = fs.getRoot().createDocumentInputStream("Data")) { existing = stream.readAllBytes(); }
            }
            fs.getRoot().createOrUpdateDocument("Data", new ByteArrayInputStream(Arrays.copyOf(existing, 1_048_576)));
            fs.writeFilesystem(out);
            enlarged = out.toByteArray();
        }
        try (var fs = new POIFSFileSystem(new ByteArrayInputStream(enlarged))) {
            check(wordStreams.containsKey("WordDocument") && wordStreams.size() >= 2, "genuine Word streams");
            for (var item : wordStreams.entrySet()) {
                try (var stream = fs.getRoot().createDocumentInputStream(item.getKey())) {
                    check(Arrays.equals(item.getValue(), stream.readAllBytes()), "binary DOC stream retained");
                }
            }
        }
        try (var server = SearchServer.start(new String[]{"--managed-bijoy-doc"})) {
            rejected(client, "large.doc", DOC, enlarged);
            long start = System.nanoTime();
            check(send(client, "POST", "/admin/documents?name=real.doc", DOC, original).statusCode() == 201, "real DOC admitted");
            var reader = send(client, "GET", "/document/text?name=real.doc", "", new byte[0]);
            check(reader.statusCode() == 200, "real DOC text");
            measure("real binary DOC HTTP ingest", original, new String(reader.body(), java.nio.charset.StandardCharsets.UTF_8), start);
            check(MessageDigest.isEqual(hash(original), hash(send(client, "GET", "/document/download?name=real.doc", "", new byte[0]).body())),
                    "real DOC original hash");
        }
        profileWorker(original);
    }

    static void profileWorker(byte[] original) throws Exception {
        Path workerJava = Path.of(System.getenv("IIT_DOC_WORKER_JAVA"));
        Path stage = Path.of(System.getenv("IIT_DOC_WORKER_STAGING"));
        var bundle = new DocWorkerBundle(Path.of(System.getenv("IIT_DOC_WORKER_INSTALL")), workerJava,
                Long.parseLong(System.getenv("IIT_DOC_WORKER_JAVA_SIZE")), System.getenv("IIT_DOC_WORKER_JAVA_SHA256"),
                System.getenv("IIT_DOC_WORKER_MANIFEST_SHA256"));
        var hooks = new DocWorkerSupervisor.Hooks() {
            @Override public Process start(ProcessBuilder builder) throws java.io.IOException {
                var command = builder.command();
                int cp = command.indexOf("-cp") + 1;
                if (cp == 0 || !command.get(cp + 1).equals("edu.du.iit.spl1.docworker.LegacyDocChild")) {
                    throw new java.io.IOException("Unexpected worker command for heap sampling");
                }
                try {
                    var classes = Path.of(HeapProbe.class.getProtectionDomain().getCodeSource().getLocation().toURI());
                    command.set(cp, command.get(cp) + java.io.File.pathSeparator + classes);
                } catch (java.net.URISyntaxException invalid) { throw new java.io.IOException(invalid); }
                command.set(cp + 1, HeapProbe.class.getName());
                return builder.start();
            }
        };
        try (var supervisor = new DocWorkerSupervisor(workerJava, stage, hooks)) {
            var expired = supervisor.invoke(original, bundle.child(), Duration.ZERO, bundle);
            check(expired.result().status() == edu.du.iit.spl1.docworker.protocol.Frame.Status.TIMEOUT
                    && !expired.started() && expired.cleaned(), "expired job does not launch a worker");
            var discovery = supervisor.invoke(original, bundle.child(BijoyRequest.discover()), DocWorkerSupervisor.DEADLINE, bundle);
            check(discovery.result().status() == edu.du.iit.spl1.docworker.protocol.Frame.Status.DISCOVERED
                    && discovery.cleaned() && Integer.valueOf(0).equals(discovery.exitCode()), "worker discovery and cleanup");
            var selected = BijoyRequest.Selection.readDiscovery(discovery.result().text());
            check(!selected.groups().isEmpty(), "retained legacy font evidence");
            var conversion = supervisor.invoke(original, bundle.child(BijoyRequest.convert(selected)),
                    DocWorkerSupervisor.DEADLINE, bundle);
            check(conversion.result().status() == edu.du.iit.spl1.docworker.protocol.Frame.Status.OK
                    && conversion.cleaned() && Integer.valueOf(0).equals(conversion.exitCode()), "worker conversion and cleanup");
            var heapLines = conversion.diagnostics().lines().filter(line -> line.startsWith("worker-heap ")).toList();
            check(!heapLines.isEmpty(), "worker heap exit measurement");
            heapLines.forEach(System.out::println);
            System.out.printf("worker conversion: groups=%d textUnits=%d elapsedMs=%.2f nativeExit=%d%n",
                    selected.groups().size(), conversion.result().text().length(),
                    conversion.elapsedNanos() / 1_000_000.0, conversion.exitCode());
        }
    }

    public static final class HeapProbe {
        public static void main(String[] args) throws Exception {
            Class.forName("edu.du.iit.spl1.docworker.LegacyDocChild").getMethod("main", String[].class)
                    .invoke(null, (Object) args);
            var heap = java.lang.management.ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
            System.err.printf("worker-heap usedBytes=%d committedBytes=%d maxBytes=%d%n",
                    heap.getUsed(), heap.getCommitted(), heap.getMax());
            for (var pool : java.lang.management.ManagementFactory.getMemoryPoolMXBeans()) {
                if (pool.getType() == java.lang.management.MemoryType.HEAP) {
                    System.err.printf("worker-heap pool=%s peakUsedBytes=%d%n", pool.getName(), pool.getPeakUsage().getUsed());
                }
            }
        }
    }

    private static void rejected(HttpClient client, String name, String type, byte[] bytes) throws Exception {
        long start = System.nanoTime();
        var response = send(client, "POST", "/admin/documents?name=" + name, type, bytes);
        check(response.statusCode() == 413 && response.headers().firstValue("X-Bijoy-Candidate-Limit").isEmpty(),
                name + " rejected as input size, status " + response.statusCode());
        measure(name + " rejected", bytes, "", start);
    }

    private static void verify(HttpClient client, byte[] bytes, String query) throws Exception {
        var original = send(client, "GET", "/document/download?name=" + ORIGINAL, "", new byte[0]);
        check(original.statusCode() == 200 && MessageDigest.isEqual(hash(bytes), hash(original.body())), "original SHA-256");
        check(new String(send(client, "GET", "/search?q=" + query, "", new byte[0]).body()).contains(ORIGINAL), "immediate retrieval");
    }

    private static byte[] hash(byte[] bytes) throws Exception { return MessageDigest.getInstance("SHA-256").digest(bytes); }

    private static void measure(String label, byte[] input, String text, long start) {
        System.out.printf("%s: bytes=%d textUnits=%d elapsedMs=%.2f%n", label, input.length, text.length(),
                (System.nanoTime() - start) / 1_000_000.0);
    }

    private static String id(HttpResponse<byte[]> response, String key) {
        var match = java.util.regex.Pattern.compile("\"" + key + "\":\"([0-9a-f]{64})\"").matcher(new String(response.body()));
        check(response.statusCode() == 200 && match.find(), key + " request");
        return match.group(1);
    }

    private static HttpResponse<byte[]> send(HttpClient client, String method, String route, String type, byte[] bytes) throws Exception {
        return request(client, method, route, type, bytes, null, false);
    }

    private static HttpResponse<byte[]> request(HttpClient client, String method, String route, String type, byte[] bytes,
                                                String operation, boolean chunked) throws Exception {
        var req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:8080" + route)).timeout(Duration.ofSeconds(45))
                .header("Authorization", "Bearer " + TOKEN);
        if (!type.isEmpty()) { req.header("Content-Type", type); }
        if (operation != null) { req.header("X-Bijoy-Operation", operation); }
        var body = chunked ? HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(bytes))
                : HttpRequest.BodyPublishers.ofByteArray(bytes);
        return client.send(req.method(method, body).build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static void writeFixtures(Path root) throws Exception {
        Files.createDirectory(root);
        Files.write(root.resolve("capacity.docx"), DocxTextExtractorTests.largeStoredFixture(DocxTextExtractor.MAX_INPUT, "harborquill"));
        Files.write(root.resolve("over-limit.docx"), DocxTextExtractorTests.largeStoredFixture(DocxTextExtractor.MAX_INPUT + 1, "overbound"));
        Files.write(root.resolve("replacement.docx"), DocxTextExtractorTests.largeStoredFixture(DocxTextExtractor.MAX_INPUT, "lanternwake"));
        Files.write(root.resolve("compressible.docx"),
                DocxTextExtractorTests.documentWithText("Ab ".repeat(49_999) + "z".repeat(50_001) + "\ud83d\ude00"));
    }

    private static void check(boolean condition, String message) {
        if (!condition) { throw new AssertionError(message); }
        passed++;
    }
}
