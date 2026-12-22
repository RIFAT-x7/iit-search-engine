import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.regex.Pattern;

/** Runs from a disposable directory with local web assets and an empty collection. */
final class BijoyCapacityBaseline {
    private static final String FORM = "application/x-www-form-urlencoded";
    private static final String DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
    private static final String BASE = "http://127.0.0.1:8080";
    private static final Path TMP = Path.of("tmp").toAbsolutePath();
    private static final String TOKEN = System.getenv("IIT_SEARCH_ADMIN_TOKEN");
    private static final Pattern IDS = Pattern.compile("\\{\"id\":(\\d+),\"text\":");

    private record Workload(String name, byte[] input, int groups, int status, String reason, boolean doc) {
        Workload(String name, byte[] input, int groups, int status, String reason) {
            this(name, input, groups, status, reason, false);
        }
    }

    private record Reply(int status, byte[] bytes, double ms) {
        String text() { return new String(bytes, StandardCharsets.UTF_8); }
    }

    public static void main(String[] args) throws Exception {
        boolean restricted = args.length == 1;
        String profile = restricted ? "--managed-bijoy-doc" : "--managed-mixed";
        Path collection = Path.of("data", profile.substring(2));
        require(!Files.exists(collection) && Path.of(System.getProperty("java.io.tmpdir")).equals(TMP),
                "Use a fresh disposable directory and absolute -Djava.io.tmpdir=<run>/tmp");
        Files.createDirectories(TMP);
        Files.createDirectory(Path.of("fixtures"));
        var corpus = new ArrayList<Workload>();
        if (restricted) {
            corpus.add(new Workload("doc-control", Files.readAllBytes(Path.of(args[0])), -1, 200, "-", true));
        } else {
            for (int count : List.of(19, 128, 255, 256, 257, 511, 512, 513, 1024, 4096)) {
                boolean mixed = count != 19;
                byte[] input = DocxTextExtractorTests.bijoyCapacityFixture(count, mixed);
                require(Arrays.equals(input, DocxTextExtractorTests.bijoyCapacityFixture(count, mixed)),
                        "Unstable fixture " + count);
                corpus.add(new Workload("groups-" + count, input, count, count <= 512 ? 200 : 413,
                        count <= 512 ? "-" : "DOCX_CANDIDATE_LIMIT"));
            }
            for (int delta : List.of(0, 1)) {
                int units = 200_000 + delta;
                int bytes = DocxTextExtractor.MAX_INPUT + delta;
                int expanded = 2_097_152 + delta;
                corpus.add(new Workload("text-" + units, DocxTextExtractorTests.documentWithText(longText(units)),
                        0, delta == 0 ? 200 : 413, delta == 0 ? "-" : "DOCX_TEXT_LIMIT"));
                var upload = DocxTextExtractorTests.largeStoredFixture(bytes, "Synthetic notice");
                require(upload.length == bytes, "Unexpected upload fixture size");
                corpus.add(new Workload("upload-" + bytes, upload, 0, delta == 0 ? 200 : 413,
                        delta == 0 ? "-" : "Content-Length / DOCX_INPUT_LIMIT"));
                corpus.add(new Workload("member-" + expanded,
                        DocxTextExtractorTests.capacityPaddedFixture(expanded, false), 0,
                        delta == 0 ? 200 : 413, delta == 0 ? "-" : "DOCX_ARCHIVE_LIMIT"));
            }
            corpus.add(new Workload("compressible-text", DocxTextExtractorTests.documentWithText(
                    "Ab ".repeat(49_999) + "z".repeat(50_001) + "\ud83d\ude00"),
                    0, 200, "-"));
        }
        for (Workload work : corpus) {
            if (!work.doc) { Files.write(Path.of("fixtures", work.name + ".docx"), work.input); }
        }
        int failures = 0;
        try (var server = SearchServer.start(new String[]{profile});
             var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()) {
            System.out.println("workload,rep,bytes,original_units,observed_candidates,discovered,"
                    + "discovery_status,discovery_ms,discovery_bytes,canonical_ms,canonical_bytes,canonical_units,commit_ms,reason");
            for (Workload work : corpus) {
                try {
                    profile(client, work, collection);
                } catch (Exception | AssertionError failure) {
                    failures++;
                    System.err.println(work.name + ": " + failure);
                }
            }
            if (!restricted) {
                var background = corpus.stream().filter(work -> work.name.equals("groups-128")).findFirst().orElseThrow();
                var target = corpus.stream().filter(work -> work.name.equals("groups-512")).findFirst().orElseThrow();
                profilePopulated(client, collection, background.input, target.input);
            }
        }
        try (var files = Files.list(TMP)) {
            require(files.findAny().isEmpty(), "Temporary directory is not empty");
        }
        System.out.println("Temporary directory empty after shutdown");
        System.out.println("JVM heap pool peaks in bytes (individual peaks, not simultaneous)");
        for (var pool : ManagementFactory.getMemoryPoolMXBeans()) {
            if (pool.getType() == java.lang.management.MemoryType.HEAP) {
                System.out.println(pool.getName() + ": " + pool.getPeakUsage().getUsed());
            }
        }
        require(failures == 0, failures + " workloads failed");
    }

    private static void profilePopulated(HttpClient client, Path collection, byte[] background, byte[] target)
            throws Exception {
        var seeded = new ArrayList<String>();
        try {
            for (int i = 0; i < 12; i++) {
                String path = "/admin/documents?name=seed-" + i + ".docx";
                require(send(client, "POST", path, DOCX, background, null).status == 201, "Seed upload failed");
                seeded.add(path);
            }
            profile(client, new Workload("groups-512-populated", target, 512, 200, "-"), collection);
        } finally {
            for (String path : seeded) {
                require(form(client, "DELETE", path, "").status == 200, "Seed cleanup failed");
            }
        }
    }

    private static String longText(int units) {
        var random = new Random(41);
        var text = new StringBuilder(units);
        for (int i = 0; i < units - 2; i++) {
            text.append(i % 5 == 4 ? ' ' : (char) ('a' + random.nextInt(26)));
        }
        return text.appendCodePoint(0x1F600).toString();
    }

    private static void profile(HttpClient client, Workload work, Path collection) throws Exception {
        for (int rep = 0; rep <= 3; rep++) {
            String name = work.name + (work.doc ? ".doc" : ".docx");
            String query = "?name=" + name;
            String type = work.doc ? "application/msword" : DOCX;
            Reply reserve = send(client, "POST", "/admin/bijoy/reservation", type, new byte[0], null);
            String operation = field(reserve, "operation");
            Reply discovery = send(client, "POST", "/admin/bijoy/discover" + query + "&operation=add",
                    type, work.input, operation);
            String session = null;
            try {
                require(discovery.status == work.status, "Unexpected discovery " + discovery.status + " " + discovery.text());
                int units = -1;
                int observed = -1;
                if (!work.doc) {
                    int[] count = {0};
                    try {
                        units = DocxTextExtractor.extract(work.input, DocxTextExtractor.LegacyConversion.bijoy2000(group -> {
                            count[0]++;
                            return false;
                        })).length();
                        observed = count[0];
                        require(observed == work.groups, "Unexpected extractor group count " + observed);
                        if (work.reason.equals("DOCX_CANDIDATE_LIMIT")) {
                            try {
                                DocxBijoySelection.discover(work.input);
                                throw new AssertionError("Candidate cap was not enforced");
                            } catch (DocumentExtractionException e) {
                                require(e.reason() == DocumentExtractionException.Reason.DOCX_CANDIDATE_LIMIT, e.toString());
                            }
                        }
                    } catch (DocumentExtractionException e) {
                        require(work.status != 200 && work.reason.contains(e.reason().name()), e.toString());
                    }
                }
                if (work.status != 200) {
                    row(work, rep, units, observed, -1, discovery, null, -1, null);
                    require(!Files.exists(collection.resolve(name)), "Rejected upload was stored");
                    continue;
                }
                session = field(discovery, "session");
                var ids = IDS.matcher(discovery.text());
                int discovered = 0;
                var form = new StringBuilder("session=").append(session);
                while (ids.find()) {
                    require(Integer.parseInt(ids.group(1)) == discovered, "Unordered candidate IDs");
                    form.append("&group=").append(discovered++);
                }
                require(work.doc || discovered == observed, "Unexpected HTTP candidate count");
                Reply preview = form(client, "POST", "/admin/bijoy/preview", form + "&view=canonical");
                require(preview.status == 200 && preview.text().contains("\"complete\":true"), "Preview failed");
                require(!Files.exists(collection.resolve(name)), "Preview published a document");
                Reply commit = form(client, "POST", "/admin/bijoy/commit", form.toString());
                require(commit.status == 200, "Commit failed " + commit.text());
                session = null;
                Reply reader = send(client, "GET", "/document/text" + query, null, new byte[0], null);
                require(reader.status == 200 && preview.text().endsWith(",\"text\":"
                        + SearchServer.jsonString(reader.text()) + "}"), "Preview differs from indexed text");
                Reply download = send(client, "GET", "/document/download" + query, null, new byte[0], null);
                require(download.status == 200 && Arrays.equals(download.bytes, work.input), "Original changed");
                require(form(client, "DELETE", "/admin/documents" + query, "").status == 200, "Cleanup delete failed");
                require(!Files.exists(collection.resolve(name)), "Cleanup left an original");
                row(work, rep, units, observed, discovered, discovery, preview, reader.text().length(), commit);
            } finally {
                Reply cancelled = session != null
                        ? form(client, "DELETE", "/admin/bijoy/session", "session=" + session)
                        : work.status != 200
                        ? form(client, "DELETE", "/admin/bijoy/discovery", "session=" + operation) : null;
                require(cancelled == null || cancelled.status == 200 || cancelled.status == 409,
                        "Reservation or session cleanup failed");
            }
        }
    }

    private static void row(Workload work, int rep, int units, int observed, int discovered,
                            Reply discovery, Reply preview, int canonicalUnits, Reply commit) {
        System.out.printf(Locale.ROOT, "%s,%d,%d,%d,%d,%d,%d,%.2f,%d,%s,%d,%d,%s,%s%n",
                work.name, rep, work.input.length, units, observed, discovered, discovery.status, discovery.ms,
                discovery.bytes.length, preview == null ? "-" : String.format(Locale.ROOT, "%.2f", preview.ms),
                preview == null ? -1 : preview.bytes.length, canonicalUnits,
                commit == null ? "-" : String.format(Locale.ROOT, "%.2f", commit.ms), work.reason);
    }

    private static String field(Reply reply, String name) {
        var match = Pattern.compile("\"" + name + "\":\"([0-9a-f]{64})\"").matcher(reply.text());
        require(reply.status == 200 && match.find(), "Missing " + name + " on HTTP " + reply.status);
        return match.group(1);
    }

    private static Reply form(HttpClient client, String method, String path, String value) throws Exception {
        return send(client, method, path, FORM, value.getBytes(StandardCharsets.US_ASCII), null);
    }

    private static Reply send(HttpClient client, String method, String path, String type, byte[] bytes,
                              String operation) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(BASE + path)).timeout(Duration.ofSeconds(45))
                .header("Authorization", "Bearer " + TOKEN)
                .method(method, HttpRequest.BodyPublishers.ofByteArray(bytes));
        if (type != null) { request.header("Content-Type", type); }
        if (operation != null) { request.header("X-Bijoy-Operation", operation); }
        long start = System.nanoTime();
        var response = client.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
        return new Reply(response.statusCode(), response.body(), (System.nanoTime() - start) / 1_000_000.0);
    }

    private static void require(boolean condition, String message) {
        if (!condition) { throw new AssertionError(message); }
    }
}
