import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public class UnicodeRetrievalTests {
    private static final TextProcessor PROCESSOR = new TextProcessor();
    private static int passed;
    private static int failed;

    @FunctionalInterface
    private interface Check { void run() throws Exception; }

    private static void run(String name, Check test) {
        try {
            test.run();
            passed++;
            System.out.println("PASS: " + name);
        } catch (Exception | AssertionError error) {
            failed++;
            System.out.println("FAIL: " + name);
            error.printStackTrace(System.out);
        }
    }

    public static void main(String[] args) throws Exception {
        run("Bangla vowel signs, virama and conjuncts", () -> tokens("বাংলা শিক্ষা ক্", "বাংলা", "শিক্ষা", "ক্"));
        run("Canonical forms and case normalization", UnicodeRetrievalTests::canonicalForms);
        run("Script-specific digits and contiguous mixed scripts",
                () -> tokens("১২ 12 JAVAবাংলা১২", "১২", "12", "javaবাংলা১২"));
        run("Punctuation, Unicode spaces, emoji and detached marks",
                () -> tokens("\u09BE\u0301বাংলা।\u2003\u20DDনদী😀মানচিত্র", "বাংলা", "নদী", "মানচিত্র"));
        run("Supplementary letters and attached Unicode marks",
                () -> tokens("\uD801\uDC00\u0301 A\u20DD", "\uD801\uDC28\u0301", "a\u20DD"));
        run("Bounded Bangla joiners and other format separators", UnicodeRetrievalTests::joiners);

        Path collection = Files.createTempDirectory("unicode-retrieval-");
        String original = "বাংলা and নদী বাংলা MAP \u09DC ১২ 12\r\n";
        try {
            Files.writeString(collection.resolve("a.txt"), original);
            Files.writeString(collection.resolve("b.txt"), "বাংলা MAP");
            Files.writeString(collection.resolve("c.txt"), "নদী MAP");
            Files.writeString(collection.resolve("d.txt"), "নদী MAP");
            Files.writeString(collection.resolve("e.txt"), "নদী and বাংলা");
            SearchEngine engine = new SearchEngine();
            engine.buildIndex(collection.toString());

            run("Keyword TF-IDF, duplicate queries and filename ties", () -> {
                List<SearchResult> results = engine.search("বাংলা map বাংলা");
                equal(rankedNames(results), List.of("a.txt", "b.txt", "e.txt", "c.txt", "d.txt"));
                equal(results.get(0).getScore(), 2 * (Math.log(6.0 / 4.0) + 1) + (Math.log(6.0 / 5.0) + 1));
                equal(results.get(0).getScore(), engine.search("বাংলা map").get(0).getScore());
                equal(rankedNames(engine.search("\u09A1\u09BC")), List.of("a.txt"));
                equal(rankedNames(engine.search("১২")), List.of("a.txt"));
            });
            run("Boolean precedence, canonical operands and validation", () -> {
                equal(names(engine.searchBoolean("বাংলা oR নদী aNd map")),
                        List.of("a.txt", "b.txt", "c.txt", "d.txt", "e.txt"));
                equal(names(engine.searchBoolean("নদী AND বাংলা OR \u09A1\u09BC")), List.of("a.txt", "e.txt"));
                for (String invalid : List.of("বাংলা OR", "বাংলা XOR নদী", "নেই AND NOT", "(বাংলা)",
                        "বাংলা-নদী", "বাংলা OR and", "\u09BE OR নদী")) {
                    try {
                        engine.searchBoolean(invalid);
                        throw new AssertionError("Accepted malformed expression: " + invalid);
                    } catch (IllegalArgumentException expected) {
                        // Parser rejects unsupported grammar and invalid normalized operands.
                    }
                }
            });
            run("Phrase token ordinals, stop words, order and document boundaries", () -> {
                equal(names(engine.searchPhrase("বাংলা and নদী")), List.of("a.txt"));
                equal(names(engine.searchPhrase("নদী and বাংলা")), List.of("e.txt"));
                equal(names(engine.searchPhrase("বাংলা নদী")), List.of());
                equal(names(engine.searchPhrase("map নদী")), List.of());
                equal(names(engine.searchPhrase("map \u09A1\u09BC ১২ 12")), List.of("a.txt"));
                equal(engine.getPositionalPostings("বাংলা").get(1), List.of(0, 3));
                equal(engine.getPositionalPostings("and").get(1), List.of(1));
            });
            run("Top-K equals the full ranked prefix including score bits", () -> {
                for (String query : List.of("বাংলা map বাংলা", "নদী", "\u09A1\u09BC ১২ 12", "অজানা")) {
                    List<SearchResult> full = engine.search(query);
                    for (int limit : List.of(1, 2, 3, 5, Integer.MAX_VALUE)) {
                        List<SearchResult> top = engine.searchTopK(query, limit);
                        equal(rankedNames(top), rankedNames(full.subList(0, Math.min(limit, full.size()))));
                        for (int i = 0; i < top.size(); i++) {
                            equal(Double.doubleToLongBits(top.get(i).getScore()),
                                    Double.doubleToLongBits(full.get(i).getScore()));
                        }
                    }
                }
            });
            run("Original bytes, presentation text and retained generation across rebuild", () -> {
                IndexedContent retained = engine.findIndexedContent("a.txt");
                equal(retained.extractedText(), original);
                equal(Arrays.equals(engine.getIndexedDocumentBytes("a.txt"), original.getBytes(StandardCharsets.UTF_8)), true);
                var postings = engine.getPositionalPostings("বাংলা");
                Files.writeString(collection.resolve("a.txt"), "নতুন মানচিত্র");
                equal(rankedNames(engine.search("\u09DC")), List.of("a.txt"));
                engine.buildIndex(collection.toString());
                equal(rankedNames(engine.search("\u09DC")), List.of());
                equal(rankedNames(engine.search("নতুন")), List.of("a.txt"));
                equal(engine.findIndexedContent("a.txt").extractedText(), "নতুন মানচিত্র");
                equal(Arrays.equals(engine.getIndexedDocumentBytes("a.txt"),
                        "নতুন মানচিত্র".getBytes(StandardCharsets.UTF_8)), true);
                equal(retained.extractedText(), original);
                equal(postings.get(1), List.of(0, 3));
            });
        } finally {
            for (String name : List.of("a.txt", "b.txt", "c.txt", "d.txt", "e.txt")) {
                Files.deleteIfExists(collection.resolve(name));
            }
            Files.deleteIfExists(collection);
        }
        System.out.println("Unicode retrieval: total passed: " + passed + "; total failed: " + failed);
        if (failed != 0) {
            System.exit(1);
        }
    }

    private static void canonicalForms() {
        tokens("\u09DC \u09A1\u09BC CAFÉ cafe\u0301", "\u09A1\u09BC", "\u09A1\u09BC", "café", "café");
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            tokens("I İ", "i", "i\u0307");
        } finally {
            Locale.setDefault(previous);
        }
        equal(PROCESSOR.process("a AN the and or is are of to in for with বাংলা"), List.of("বাংলা"));
    }

    private static void joiners() {
        tokens("ক্\u200Dষ ক্\u200Cষ ক্ষ \u09DC্\u200Dক",
                "ক্\u200Dষ", "ক্\u200Cষ", "ক্ষ", "\u09A1\u09BC্\u200Dক");
        tokens("ক্\u200D\u200Cষ ক\u200Dষ ক্\u200Dঅ ক্\u200D \u200Dষ A\u200CB ক্\u200Bষ A\u2060B",
                "ক্", "ষ", "ক", "ষ", "ক্", "অ", "ক্", "ষ", "a", "b", "ক্", "ষ", "a", "b");
    }

    private static List<String> names(List<Document> documents) {
        return documents.stream().map(Document::getFilename).toList();
    }

    private static List<String> rankedNames(List<SearchResult> results) {
        return results.stream().map(result -> result.getDocument().getFilename()).toList();
    }

    private static void tokens(String text, String... expected) {
        equal(PROCESSOR.tokenize(text), List.of(expected));
    }

    private static void equal(Object actual, Object expected) {
        if (!expected.equals(actual)) {
            throw new AssertionError("Expected " + expected + " but got " + actual);
        }
    }
}
