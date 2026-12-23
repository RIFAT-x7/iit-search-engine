import java.lang.management.ManagementFactory;
import java.lang.management.MemoryType;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;

/** Deterministic operational workload. Pass a fresh output path in the ignored workspace. */
final class Phase7gOperationalTests {
    private static final String TARGET = "notice-0000.txt";
    private static final String BANGLA = "\u09ac\u09be\u0982\u09b2\u09be";
    private static int passed;

    public static void main(String[] args) throws Exception {
        Path root = Files.createDirectory(Path.of(args[0]));
        int count = Integer.parseInt(args[1]);
        if (count < 8 || count > 300) { throw new IllegalArgumentException("Expected 8 to 300 documents"); }
        boolean fixtures = args.length == 3 && args[2].equals("fixtures");
        boolean nearBytes = args.length == 3 && args[2].equals("near-bytes");
        Path collection = fixtures ? root : Files.createDirectory(root.resolve("collection"));
        byte[] pdf = PdfTextExtractorTests.pdf("Harbor registry meeting minutes");
        byte[] docx = DocxTextExtractorTests.documentWithText(BANGLA + " harbor registry");
        long originals = 0;
        String body = (count <= 100 ? "section notice verified schedule ledger " : "i j k n p ").repeat(380);
        for (int i = 0; i < count; i++) {
            String base = String.format(java.util.Locale.ROOT, "notice-%04d", i);
            String ext = i % 20 == 18 ? ".pdf" : i % 20 == 19 ? ".docx" : ".txt";
            byte[] bytes = switch (ext) {
                case ".pdf" -> pdf;
                case ".docx" -> nearBytes && i % 40 == 19
                        ? DocxTextExtractorTests.largeStoredFixture(DocxTextExtractor.MAX_INPUT, BANGLA + " harbor registry") : docx;
                default -> (BANGLA + " harbor registry minute ledger item " + i + "\n"
                        + body).getBytes(StandardCharsets.UTF_8);
            };
            originals += bytes.length;
            Files.write(collection.resolve(base + ext), bytes);
        }
        System.out.printf("workload files=%d originalBytes=%d%n", count, originals);
        if (fixtures) { return; }
        byte[] previous = Files.readAllBytes(collection.resolve(TARGET));
        byte[] replacement = (BANGLA + " lanternwake harbor registry").getBytes(StandardCharsets.UTF_8);
        long start = System.nanoTime();
        try (var store = DocumentStore.openMixed(collection)) {
            elapsed("initial-open", start);
            check(store.listDocumentNames().size() == count, "initial count");
            var engine = store.getSearchEngine();
            var queries = new long[120];
            for (int i = 0; i < queries.length; i++) {
                long begin = System.nanoTime();
                var ranked = engine.search(BANGLA + " harbor");
                check(ranked.size() >= count / 2 && sameRanking(engine.searchTopK(BANGLA + " harbor", 10), ranked.subList(0, 10))
                        && engine.searchPhrase("harbor registry").size() == count
                        && engine.searchBoolean("harbor AND registry").size() == count, "retrieval parity");
                queries[i] = System.nanoTime() - begin;
            }
            distribution("keyword+topk+phrase+boolean", queries);
            repeat("replace", i -> store.replace(TARGET, (i % 2 == 0) ? replacement : previous));
            check(MessageDigest.isEqual(hash(replacement), hash(engine.getIndexedDocumentBytes(TARGET))), "replacement original");
            check(!engine.search("lanternwake").isEmpty(), "immediate search");
            try { store.replace(TARGET, new byte[]{0}); throw new AssertionError("invalid replacement accepted"); }
            catch (java.io.IOException | IllegalArgumentException expected) {
                check(MessageDigest.isEqual(hash(replacement), hash(engine.getIndexedDocumentBytes(TARGET))), "failed replacement original");
            }
            var delete = new long[5];
            var add = new long[5];
            for (int i = 0; i < delete.length; i++) {
                long begin = System.nanoTime();
                store.delete(TARGET);
                delete[i] = System.nanoTime() - begin;
                check(engine.getIndexedDocumentBytes(TARGET) == null, "deletion publication");
                begin = System.nanoTime();
                store.add(TARGET, replacement);
                add[i] = System.nanoTime() - begin;
            }
            distribution("delete", delete);
            distribution("add", add);
            start = System.nanoTime();
            store.reload();
            elapsed("reload", start);
            check(engine.search("lanternwake").size() == 1, "reload");
        }
        start = System.nanoTime();
        try (var store = DocumentStore.openMixed(collection)) {
            elapsed("restart-open", start);
            check(store.getSearchEngine().search("lanternwake").size() == 1
                    && MessageDigest.isEqual(hash(replacement), hash(Files.readAllBytes(collection.resolve(TARGET)))), "restart");
        }
        for (var pool : ManagementFactory.getMemoryPoolMXBeans()) {
            if (pool.getType() == MemoryType.HEAP) {
                System.out.println(pool.getName() + " peak-used-bytes=" + pool.getPeakUsage().getUsed());
            }
        }
        System.out.printf("Operational workload: total passed: %d; total failed: 0; total skipped: 0%n", passed);
    }

    private static boolean sameRanking(java.util.List<SearchResult> actual, java.util.List<SearchResult> expected) {
        if (actual.size() != expected.size()) { return false; }
        for (int i = 0; i < actual.size(); i++) {
            if (!actual.get(i).getDocument().getFilename().equals(expected.get(i).getDocument().getFilename())
                    || Double.compare(actual.get(i).getScore(), expected.get(i).getScore()) != 0) { return false; }
        }
        return true;
    }

    private static byte[] hash(byte[] data) throws Exception { return MessageDigest.getInstance("SHA-256").digest(data); }
    private static void elapsed(String label, long start) { System.out.printf("%s ms=%.2f%n", label, (System.nanoTime() - start) / 1e6); }
    private static void distribution(String label, long[] times) {
        Arrays.sort(times);
        System.out.printf("%s n=%d medianMs=%.2f p95Ms=%.2f%n", label, times.length,
                times[times.length / 2] / 1e6, times[(int) Math.ceil(times.length * 0.95) - 1] / 1e6);
    }
    private static void repeat(String label, Operation action) throws Exception {
        var times = new long[7];
        var allocations = new long[times.length];
        var bean = ManagementFactory.getThreadMXBean();
        var threads = bean instanceof com.sun.management.ThreadMXBean extended && extended.isThreadAllocatedMemorySupported()
                && extended.isThreadAllocatedMemoryEnabled() ? extended : null;
        long thread = Thread.currentThread().threadId();
        for (int i = 0; i < times.length; i++) {
            long before = threads == null ? 0 : threads.getThreadAllocatedBytes(thread);
            long begin = System.nanoTime();
            action.run(i);
            times[i] = System.nanoTime() - begin;
            if (threads != null) { allocations[i] = threads.getThreadAllocatedBytes(thread) - before; }
        }
        distribution(label, times);
        if (threads != null) {
            Arrays.sort(allocations);
            System.out.printf("%s median-thread-allocated-bytes=%d%n", label, allocations[allocations.length / 2]);
        }
    }
    private static void check(boolean condition, String message) { if (!condition) { throw new AssertionError(message); } passed++; }
    @FunctionalInterface private interface Operation { void run(int iteration) throws Exception; }
}
