import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

final class ClassicalRetrievalTests {
    private static final ClassicalRetrieval.Mode FUZZY = ClassicalRetrieval.Mode.FUZZY;
    private static final ClassicalRetrieval.Mode PREFIX = ClassicalRetrieval.Mode.PREFIX;
    private static final ClassicalRetrieval.Mode SUBSTRING = ClassicalRetrieval.Mode.SUBSTRING;
    static final Path FIXTURES = Path.of("tests/fixtures/classical-retrieval");
    private static int passed;

    public static void main(String[] args) throws Exception {
        compareDistances();
        var engine = new SearchEngine();
        engine.buildIndex(FIXTURES.resolve("collection").toString());
        var exact = engine.searchClassical("harbor", FUZZY, null);
        check(names(exact).equals(List.of("01-harbor.txt", "02-harbour.txt", "05-barbor.txt"))
                && exact.hits().getFirst().score() > exact.hits().get(1).score(), "Exact ranks above one-edit alternatives and ties use filenames");
        check(names(engine.searchClassical("harbour", FUZZY, null)).equals(List.of("02-harbour.txt", "01-harbor.txt")), "Fuzzy deletion");
        check(names(engine.searchClassical("harbr", FUZZY, null)).equals(List.of("01-harbor.txt")), "Fuzzy insertion");
        check(names(engine.searchClassical("harbcr", FUZZY, null)).equals(List.of("01-harbor.txt")), "Fuzzy substitution");
        check(names(engine.searchClassical("harbr", PREFIX, null)).isEmpty()
                && names(engine.searchClassical("habror", FUZZY, null)).isEmpty(), "Prefix does not correct typos and transposition costs two");
        check(names(engine.searchClassical("harbor", PREFIX, null)).equals(List.of("01-harbor.txt", "03-harborlight.txt")),
                "Prefix ranks exact first and excludes interior occurrence");
        check(names(engine.searchClassical("harbor", SUBSTRING, null))
                .equals(List.of("01-harbor.txt", "04-seaharbor.txt", "03-harborlight.txt")), "Substring includes interior occurrence and favors shorter extensions");
        check(names(engine.searchClassical("zzz", FUZZY, null)).isEmpty()
                && names(engine.searchClassical("map", FUZZY, null)).equals(List.of("06-map.txt"))
                && names(engine.searchClassical("har", FUZZY, null)).isEmpty(), "Short fuzzy words are exact only");
        check(names(engine.searchClassical("মানচিতর", FUZZY, null)).equals(List.of("01-harbor.txt", "02-harbour.txt")), "Bangla edit");
        var mixed = engine.searchClassical("“HARBR”, মানচিতর! harbr", FUZZY, null);
        check(names(mixed).equals(List.of("01-harbor.txt"))
                && mixed.hits().getFirst().matchedTerms().equals(List.of("harbor", "মানচিত্র")),
                "Mixed terms, repeated query, case, punctuation and verified terms");
        check(names(engine.searchClassical("archive harbor", FUZZY, null)).isEmpty(), "All distinct terms are required");
        check(names(engine.searchClassical("CAFÉ", FUZZY, null)).equals(List.of("01-harbor.txt"))
                && engine.searchClassical("cafe\u0301", PREFIX, null).hits().getFirst().score() == 1000, "NFC and root lowercase");
        check(names(engine.searchClassical("মানচিত্র", SUBSTRING, null))
                .equals(List.of("01-harbor.txt", "02-harbour.txt", "06-map.txt")), "Bangla interior match");
        var twoEdits = engine.searchClassical("harboxligjt", FUZZY, null);
        check(names(twoEdits).equals(List.of("03-harborlight.txt"))
                && twoEdits.hits().getFirst().score() == 1, "Long fuzzy words allow two edits and score below one edit");
        check(engine.search("harbr").isEmpty() && engine.searchPhrase("harbr registry").isEmpty()
                && engine.searchBoolean("harbr AND registry").isEmpty(), "Legacy search modes stay exact");
        for (var mode : ClassicalRetrieval.Mode.values()) {
            var all = engine.searchClassical("harbor", mode, null).hits();
            check(engine.searchClassical("harbor", mode, 1).hits().equals(all.subList(0, 1))
                    && engine.searchClassical("Harbor harbor", mode, Integer.MAX_VALUE).hits().equals(all),
                    mode + " Top-K and repetition are consistent");
        }
        rejects(() -> engine.searchClassical("ha", PREFIX, null), "at least 3");
        rejects(() -> engine.searchClassical("হা", SUBSTRING, null), "at least 3");
        rejects(() -> engine.searchClassical("The and !!!", FUZZY, null), "1 to 6");
        rejects(() -> engine.searchClassical("one two three four five six seven", FUZZY, null), "1 to 6");
        rejects(() -> engine.searchClassical("x".repeat(65), FUZZY, null), "64 Unicode");
        rejects(() -> engine.searchClassical("!".repeat(513), FUZZY, null), "512");
        rejects(() -> engine.searchClassical("harbor", FUZZY, 0), "Top-K");
        exerciseWorkLimits();
        exerciseManagedPublication();
        System.out.printf("Classical retrieval: total passed: %d; total failed: 0%n", passed);
    }

    static List<String> names(ClassicalRetrieval.Outcome result) {
        return result.hits().stream().map(hit -> hit.document().getFilename()).toList();
    }

    private static void compareDistances() {
        var words = new ArrayList<>(List.of(""));
        String[] alphabet = {"a", "ক", "𐐨", "\u09cd"};
        for (int length = 1, start = 0; length <= 4; length++) {
            int end = words.size();
            for (int i = start; i < end; i++) {
                for (String tail : alphabet) { words.add(words.get(i) + tail); }
            }
            start = end;
        }
        for (String left : words) {
            var distance = new BoundedEditDistance(left.codePoints().toArray());
            for (String right : words) {
                int length = right.codePointCount(0, right.length());
                int expected = referenceDistance(left, right);
                for (int limit = 0; limit <= 2; limit++) {
                    if (distance.distance(right, length, limit) != Math.min(expected, limit + 1)) {
                        throw new AssertionError("Distance mismatch for " + left + " / " + right + " at " + limit);
                    }
                }
            }
        }
        check(true, "Banded and full Levenshtein agree on 348,843 reusable-row cases (including marks and supplementary letters)");
        check(ClassicalRetrieval.editLimit(3) == 0 && ClassicalRetrieval.editLimit(4) == 1
                && ClassicalRetrieval.editLimit(7) == 1 && ClassicalRetrieval.editLimit(8) == 2, "Threshold boundaries");
    }

    private static int referenceDistance(String left, String right) {
        int[] a = left.codePoints().toArray();
        int[] b = right.codePoints().toArray();
        int[][] table = new int[a.length + 1][b.length + 1];
        for (int i = 0; i <= a.length; i++) { table[i][0] = i; }
        for (int j = 0; j <= b.length; j++) { table[0][j] = j; }
        for (int i = 1; i <= a.length; i++) {
            for (int j = 1; j <= b.length; j++) {
                table[i][j] = Math.min(Math.min(table[i - 1][j] + 1, table[i][j - 1] + 1),
                        table[i - 1][j - 1] + (a[i - 1] == b[j - 1] ? 0 : 1));
            }
        }
        return table[a.length][b.length];
    }

    private static void exerciseWorkLimits() {
        var index = new InvertedIndex();
        var doc = new Document(1, "bulk.txt");
        List<String> tokens = java.util.stream.IntStream.range(0, 65).mapToObj(i -> "broad" + i).toList();
        index.addDocument(doc, tokens);
        List<String> vocabulary = index.sortedVocabulary();
        for (var mode : List.of(PREFIX, SUBSTRING)) {
            rejects(() -> ClassicalRetrieval.search("broad", mode, 1, vocabulary, index, List.of(doc)), "64 indexed terms");
        }
        var misses = java.util.stream.IntStream.rangeClosed(0, ClassicalRetrieval.MAX_VISITS)
                .mapToObj(i -> "xyz" + (1_000_000 + i)).toList();
        rejects(() -> ClassicalRetrieval.search("broad", SUBSTRING, null, misses, index, List.of(doc)), "work limit");
        var expensive = java.util.stream.IntStream.range(0, 1100)
                .mapToObj(i -> "x".repeat(116) + (1000 + i)).toList();
        rejects(() -> ClassicalRetrieval.search("z".repeat(64), SUBSTRING, null, expensive, index, List.of(doc)), "work limit");
        var common = new InvertedIndex();
        List<Document> docs = new ArrayList<>();
        for (int id = 1; id <= ClassicalRetrieval.MAX_POSTINGS + 1; id++) {
            var next = new Document(id, id + ".txt");
            docs.add(next);
            common.addDocument(next, List.of("common"));
        }
        var commonVocabulary = common.sortedVocabulary();
        rejects(() -> ClassicalRetrieval.search("common", PREFIX, 1, commonVocabulary, common, docs), "work limit");
        var many = new InvertedIndex();
        docs.subList(0, ClassicalRetrieval.MAX_HITS + 1).forEach(d -> many.addDocument(d, List.of("common")));
        rejects(() -> ClassicalRetrieval.search("common", PREFIX, 1, commonVocabulary, many, docs), "2,000 documents");
    }

    private static void exerciseManagedPublication() throws Exception {
        var root = Files.createTempDirectory("iit-classical-");
        try (AutoCloseable cleanup = () -> {
            // The test owns this temporary tree; Files.walk does not follow links.
            try (var entries = Files.walk(root)) {
                for (Path path : entries.sorted(Comparator.reverseOrder()).toList()) { Files.delete(path); }
            }
        }) {
            byte[] content = "মানচিত্র harbor".getBytes(StandardCharsets.UTF_8);
            try (var store = DocumentStore.openMixed(root)) {
                var engine = store.getSearchEngine();
                store.add("note.txt", content);
                check(names(engine.searchClassical("harb মানচি", PREFIX, null)).equals(List.of("note.txt")), "Managed add publishes the vocabulary");
                byte[] replacement = "lantern".getBytes(StandardCharsets.UTF_8);
                store.replace("note.txt", replacement);
                check(names(engine.searchClassical("harb", PREFIX, null)).isEmpty()
                        && names(engine.searchClassical("ntern", SUBSTRING, null)).equals(List.of("note.txt")), "Replacement removes obsolete vocabulary");
                try {
                    store.replace("note.txt", new byte[]{(byte) 0xff});
                    throw new AssertionError("Expected invalid UTF-8 rejection");
                } catch (IllegalArgumentException expected) {
                    check(names(engine.searchClassical("lantrn", FUZZY, null)).equals(List.of("note.txt")),
                            "Failed replacement leaves published matching generation intact");
                }
            }
            try (var store = DocumentStore.openMixed(root)) {
                var engine = store.getSearchEngine();
                check(names(engine.searchClassical("lant", PREFIX, null)).equals(List.of("note.txt")), "Restart reconstructs vocabulary");
                store.delete("note.txt");
                check(names(engine.searchClassical("lant", PREFIX, null)).isEmpty(), "Delete publishes the reduced vocabulary");
            }
        }
    }

    private static void rejects(Runnable action, String fragment) {
        try { action.run(); }
        catch (IllegalArgumentException expected) {
            check(expected.getMessage().contains(fragment), "Budget or validation error identifies " + fragment);
            return;
        }
        throw new AssertionError("Expected rejection: " + fragment);
    }

    private static void check(boolean condition, String message) {
        if (!condition) { throw new AssertionError(message); }
        passed++;
        System.out.println("PASS: " + message);
    }
}
