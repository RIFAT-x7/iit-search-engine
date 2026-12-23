import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.IntSupplier;

/** Single-threaded in-process measurements. The optional gram structure exists only here. */
final class ClassicalRetrievalBenchmark {
    private static final int WARMUP = 100;
    private static final int SAMPLES = 300;
    private static final ThreadMXBean ALLOCATION = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    private static final long THREAD = Thread.currentThread().threadId();
    private static volatile int sink;

    record Query(ClassicalRetrieval.Mode mode, String text) { }

    public static void main(String[] args) throws Exception {
        Locale.setDefault(Locale.ROOT);
        Path output = Files.createDirectory(Path.of(args[0]));
        Path operational = output.resolve("operational");
        Phase7gOperationalTests.main(new String[]{operational.toString(), "250", "fixtures"});
        Path diverse = Files.createDirectory(output.resolve("diverse"));
        for (int i = 0; i < 250; i++) {
            var text = new StringBuilder("বাংলা inventory harbor\n");
            for (int j = 0; j < 120; j++) {
                text.append("folio").append(Integer.toHexString(0x10000 + i * 120 + j)).append("entry ");
            }
            Files.writeString(diverse.resolve("catalog-" + i + ".txt"), text);
        }
        var small = new SearchEngine();
        small.buildIndex(ClassicalRetrievalTests.FIXTURES.resolve("collection").toString());
        quality(small);
        profile("bilingual", small, ClassicalRetrievalTests.FIXTURES.resolve("collection"), List.of(
                new Query(ClassicalRetrieval.Mode.FUZZY, "harbr মানচিতর"),
                new Query(ClassicalRetrieval.Mode.PREFIX, "মানচি"),
                new Query(ClassicalRetrieval.Mode.SUBSTRING, "harbor")));
        try (var mixed = DocumentStore.openMixed(operational); var catalog = DocumentStore.openMixed(diverse)) {
            profile("operational", mixed.getSearchEngine(), operational, List.of(
                    new Query(ClassicalRetrieval.Mode.FUZZY, "harbr regstry"),
                    new Query(ClassicalRetrieval.Mode.PREFIX, "reg"),
                    new Query(ClassicalRetrieval.Mode.SUBSTRING, "gistry")));
            profile("diverse", catalog.getSearchEngine(), diverse, List.of(
                    new Query(ClassicalRetrieval.Mode.FUZZY, "inventori"),
                    new Query(ClassicalRetrieval.Mode.PREFIX, "folio10ea"),
                    new Query(ClassicalRetrieval.Mode.SUBSTRING, "0ea2entry")));
        }
    }

    private static void quality(SearchEngine engine) throws Exception {
        int tp = 0;
        int fp = 0;
        int fn = 0;
        for (String row : Files.readAllLines(ClassicalRetrievalTests.FIXTURES.resolve("judgments.tsv"))) {
            if (row.isBlank() || row.startsWith("#")) { continue; }
            String[] fields = row.split("\t", -1);
            Set<String> relevant = fields[2].equals("-") ? Set.of() : Set.of(fields[2].split(","));
            var result = engine.searchClassical(fields[1], ClassicalRetrieval.Mode.fromWire(fields[0]), null);
            Set<String> found = Set.copyOf(ClassicalRetrievalTests.names(result));
            var unexpected = new TreeSet<>(found);
            unexpected.removeAll(relevant);
            var missed = new TreeSet<>(relevant);
            missed.removeAll(found);
            tp += found.size() - unexpected.size();
            fp += unexpected.size();
            fn += missed.size();
            System.out.printf("quality %s %s found=%s falsePositive=%s missed=%s%n",
                    fields[0], fields[1], ClassicalRetrievalTests.names(result), unexpected, missed);
        }
        System.out.printf("quality micro TP=%d FP=%d FN=%d precision=%.3f recall=%.3f%n",
                tp, fp, fn, tp / (double) (tp + fp), tp / (double) (tp + fn));
    }

    private static void profile(String workload, SearchEngine engine, Path directory, List<Query> queries) throws Exception {
        Set<String> terms = new TreeSet<>();
        int positions = 0;
        TextProcessor processor = new TextProcessor();
        try (var files = Files.list(directory)) {
            for (Path file : files.toList()) {
                var content = engine.findIndexedContent(file.getFileName().toString());
                if (content == null) { continue; }
                var tokens = processor.process(content.extractedText());
                positions += tokens.size();
                terms.addAll(tokens);
            }
        }
        if (terms.size() != engine.getUniqueTermCount() || positions != engine.getTotalTokens()) {
            throw new AssertionError("Benchmark vocabulary differs from indexed vocabulary.");
        }
        var vocabulary = List.copyOf(terms);
        System.out.printf("%s documents=%d positions=%d terms=%d sortedReferenceBytesAt4=%d%n", workload,
                engine.getDocumentCount(), positions, vocabulary.size(), 4L * vocabulary.size());
        for (Query query : queries) {
            var all = engine.searchClassical(query.text(), query.mode(), null);
            var top = engine.searchClassical(query.text(), query.mode(), 10);
            if (!top.hits().equals(all.hits().subList(0, Math.min(10, all.hits().size())))) {
                throw new AssertionError("Benchmark Top-K mismatch.");
            }
            var counts = all.counts();
            System.out.printf("%s %s %s hits=%d visits=%d expansions=%d postings=%d work=%d%n",
                    workload, query.mode(), query.text(), all.hits().size(), counts.vocabularyVisits(),
                    counts.expansions(), counts.postingVisits(), counts.work());
            sample(workload + " " + query.mode() + " all", () ->
                    engine.searchClassical(query.text(), query.mode(), null).hits().size());
            sample(workload + " " + query.mode() + " top10", () ->
                    engine.searchClassical(query.text(), query.mode(), 10).hits().size());
        }
        compareSubstringEnumeration(workload, vocabulary, queries.getLast().text());
    }

    private static void compareSubstringEnumeration(String workload, List<String> vocabulary, String query) {
        long allocated = ALLOCATION.getThreadAllocatedBytes(THREAD);
        long start = System.nanoTime();
        Map<String, List<String>> grams = new HashMap<>();
        for (String term : vocabulary) {
            int n = term.codePointCount(0, term.length());
            if (n > ClassicalRetrieval.MAX_PARTIAL_TARGET_POINTS) { continue; }
            Set<String> seen = new HashSet<>();
            for (int i = 0, from = 0; i <= n - 3; i++) {
                String gram = term.substring(from, term.offsetByCodePoints(from, 3));
                if (seen.add(gram)) { grams.computeIfAbsent(gram, unused -> new ArrayList<>()).add(term); }
                from += Character.charCount(term.codePointAt(from));
            }
        }
        long build = System.nanoTime() - start;
        long buildAllocation = ALLOCATION.getThreadAllocatedBytes(THREAD) - allocated;
        // Any substring hit must include its first three code points.
        List<String> shortlist = grams.getOrDefault(query.substring(0, query.offsetByCodePoints(0, 3)), List.of());
        int refs = grams.values().stream().mapToInt(List::size).sum();
        if (substringCount(vocabulary, query) != substringCount(shortlist, query)) {
            throw new AssertionError("Experimental gram shortlist dropped substring matches.");
        }
        System.out.printf("%s trigram buckets=%d termRefs=%d shortlist=%d buildMs=%.3f buildAllocatedB=%d%n",
                workload, grams.size(), refs, shortlist.size(), build / 1e6, buildAllocation);
        sample(workload + " substring enumeration scan", () -> substringCount(vocabulary, query));
        sample(workload + " substring enumeration shortlist", () -> substringCount(shortlist, query));
    }

    private static int substringCount(List<String> terms, String query) {
        int matches = 0;
        for (String term : terms) {
            if (term.contains(query) && term.codePointCount(0, term.length()) <= ClassicalRetrieval.MAX_PARTIAL_TARGET_POINTS) { matches++; }
        }
        return matches;
    }

    private static void sample(String label, IntSupplier query) {
        for (int i = 0; i < WARMUP; i++) { sink = query.getAsInt(); }
        long[] nanos = new long[SAMPLES];
        long[] bytes = new long[SAMPLES];
        for (int i = 0; i < SAMPLES; i++) {
            long before = ALLOCATION.getThreadAllocatedBytes(THREAD);
            long start = System.nanoTime();
            sink = query.getAsInt();
            nanos[i] = System.nanoTime() - start;
            bytes[i] = ALLOCATION.getThreadAllocatedBytes(THREAD) - before;
        }
        Arrays.sort(nanos);
        Arrays.sort(bytes);
        System.out.printf("%s p50Ms=%.4f p95Ms=%.4f allocP50B=%d%n",
                label, nanos[SAMPLES / 2 - 1] / 1e6, nanos[SAMPLES * 95 / 100 - 1] / 1e6, bytes[SAMPLES / 2 - 1]);
    }
}
