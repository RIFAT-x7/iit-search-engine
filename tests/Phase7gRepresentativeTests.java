import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.List;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;

/** Measures extraction on the retained, authorized corpus without publishing the inputs or text. */
final class Phase7gRepresentativeTests {
    private static final String STUDENTS = "Students must submit their applications before the deadline";
    private static final String POEM = "\u0986\u09ae\u09be\u09b0";
    private static final String POEM_PHRASE = "\u09b8\u09cb\u09a8\u09be\u09b0 \u09ac\u09be\u0982\u09b2\u09be";
    private static final String NATIVE = "\u0986\u09ac\u09be\u09b8\u09bf\u0995";
    private static final String LEGACY = "\u09b8\u09b0\u09cd\u09ac\u09cb\u099a\u09cd\u099a";
    private static int passed;

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]);
        Path output = Files.createDirectory(Path.of(args[1]));
        Path stage = Files.createDirectory(output.resolve("stage"));
        Path worker = Path.of(args[2]);
        Path workerJava = Path.of(args[3]);
        try (var adapter = new LegacyDocAdapter(worker, stage, workerJava, Long.parseLong(args[4]), args[5], args[6]);
             var store = DocumentStore.openRestrictedDoc(output.resolve("collection"), adapter)) {
            for (String stem : List.of("Unicode Bangla", "Unicode Bangla + English",
                    "Unicode Bangla + Bijoy Bangla + English", "Bijoy Bangla")) {
                for (String extension : List.of("pdf", "docx", "doc")) {
                    String name = stem + "." + extension;
                    Path file = fixtures.resolve(name);
                    if (!Files.isRegularFile(file)) {
                        if (extension.equals("doc") && stem.equals("Unicode Bangla + English")) { continue; }
                        throw new IllegalStateException("Missing retained fixture " + name);
                    }
                    byte[] original = Files.readAllBytes(file);
                    long start = System.nanoTime();
                    int groups = 0;
                    if (extension.equals("doc")) {
                        var selection = adapter.discoverBijoy(original);
                        groups = selection.groups().size();
                        if (groups != 0) { store.addBijoyDoc(name, original, selection); }
                        else { store.add(name, original); }
                    } else if (extension.equals("docx")) {
                        var found = DocxBijoySelection.discover(original);
                        groups = found.groups().size();
                        if (groups != 0) {
                            var indexes = java.util.stream.IntStream.range(0, groups).boxed().toList();
                            store.addBijoyDocx(name, original, new DocxBijoySelection.Selection(
                                    found.binding(), DocxBijoySelection.CONVERTER_VERSION, indexes));
                        } else { store.add(name, original); }
                    } else { store.add(name, original); }
                    double millis = (System.nanoTime() - start) / 1e6;
                    var engine = store.getSearchEngine();
                    var indexed = engine.findIndexedContent(name);
                    check(MessageDigest.isEqual(hash(original), hash(indexed.copyOriginalBytes())), "original SHA-256 " + name);
                    String text = indexed.extractedText();
                    int banglaLetters = (int) text.codePoints().filter(cp -> cp >= 0x0980 && cp <= 0x09ff
                            && Character.isLetter(cp)).count();
                    String expectedNative = stem.contains("Bijoy") ? NATIVE : POEM;
                    boolean nativeHit = engine.search(expectedNative).stream().anyMatch(r -> name.equals(r.getDocument().getFilename()));
                    boolean legacyHit = engine.search(LEGACY).stream().anyMatch(r -> name.equals(r.getDocument().getFilename()));
                    boolean englishPhrase = engine.searchPhrase(STUDENTS).stream().anyMatch(d -> name.equals(d.getFilename()));
                    if (!extension.equals("pdf")) {
                        check((groups > 0) == stem.contains("Bijoy"), "font-based candidates " + name);
                        check(stem.startsWith("Unicode") ? nativeHit : legacyHit, "Bangla retrieval " + name);
                        if (stem.contains("Bijoy") && stem.endsWith("English")) { check(englishPhrase, "English phrase " + name); }
                    }
                    System.out.printf("%s bytes=%d units=%d banglaLetters=%d groups=%d nativeHit=%b convertedHit=%b englishPhrase=%b ms=%.2f%n",
                            name, original.length, text.length(), banglaLetters, groups, nativeHit, legacyHit, englishPhrase, millis);
                    if (extension.equals("pdf")) {
                        boolean poemPhrase = engine.searchPhrase(POEM_PHRASE).stream().anyMatch(d -> name.equals(d.getFilename()));
                        System.out.println("PDF known poem phrase hit=" + poemPhrase);
                        inspectFonts(original);
                    }
                }
            }
        }
        try (var adapter = new LegacyDocAdapter(worker, stage, workerJava, Long.parseLong(args[4]), args[5], args[6]);
             var restored = DocumentStore.openRestrictedDoc(output.resolve("collection"), adapter)) {
            check(restored.listDocumentNames().size() == 11
                    && restored.getSearchEngine().search(LEGACY).size() >= 2, "retained originals and reviewed conversion survived restart");
        }
        Phase7fCapacityTests.profileWorker(Files.readAllBytes(fixtures.resolve("Bijoy Bangla.doc")));
        try (var children = Files.list(stage)) { check(children.findAny().isEmpty(), "worker staging empty"); }
        System.out.printf("Representative corpus: total passed: %d; total failed: 0; total skipped: 0%n", passed);
    }

    private static void inspectFonts(byte[] bytes) throws Exception {
        try (var pdf = Loader.loadPDF(bytes)) {
            var fonts = new HashSet<String>();
            for (var page : pdf.getPages()) {
                if (page.getResources() == null) { continue; }
                for (var name : page.getResources().getFontNames()) {
                    var font = page.getResources().getFont(name);
                    fonts.add(font.getName() + " /ToUnicode=" + font.getCOSObject().containsKey(COSName.TO_UNICODE));
                }
            }
            System.out.println("PDF pages=" + pdf.getNumberOfPages() + " page-resource fonts=" + new java.util.TreeSet<>(fonts));
        }
    }

    private static byte[] hash(byte[] data) throws Exception { return MessageDigest.getInstance("SHA-256").digest(data); }
    private static void check(boolean condition, String message) { if (!condition) { throw new AssertionError(message); } passed++; }
}
