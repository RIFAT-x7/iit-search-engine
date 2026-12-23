import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Map;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.apache.pdfbox.pdmodel.font.PDTrueTypeFont;
import org.apache.pdfbox.pdmodel.font.encoding.WinAnsiEncoding;

/** Small synthetic controls for mappings and geometry. Rendered Latin outlines are schematic. */
final class PdfFidelityTests {
    static final String PHRASE = "সোনার বাংলা";
    static final String MIXED = PHRASE + "\nHarbor registry";
    private static int passed;

    public static void main(String[] args) throws Exception {
        if (args.length == 2 && args[0].equals("fixtures")) {
            writeFixtures(Path.of(args[1]));
            return;
        }
        byte[] repaired = mixedPdf();
        check(PdfTextExtractor.extract(repaired).equals(MIXED), "Ink-bearing placeholder inside a mapped Bangla cluster");
        check(PdfTextExtractor.extract(mapped("L AN B", false, false)).equals("স োনার বাংলা"),
                "A real explicit word space is preserved even before a dependent sign");
        var split = PdfTextExtractor.extract(mapped("LXAN B", true, false)).lines().map(String::stripTrailing).toList();
        check(split.equals(java.util.List.of("স", "োনার বাংলা")),
                "Repair never crosses the physical line boundary");
        check(PdfTextExtractor.extract(mapped("KJ D", false, false)).equals("র্ক ক্ষ"),
                "A mapped virama continuation and conjunct preserve code point order");
        rejects("PDF_LEGACY_FONT", mapped("ABC", false, true));
        rejects("NO_MEANINGFUL_TEXT", PdfTextExtractorTests.imagePdf(false));
        rejects("INVALID_PDF", "bad PDF".getBytes(StandardCharsets.US_ASCII));
        check(PdfTextExtractor.extract(PdfTextExtractorTests.pdf("English  text")).equals("English  text"),
                "English control and explicit double space");
        Path root = Files.createTempDirectory("iit-pdf-fidelity-");
        try {
            try (var store = DocumentStore.openMixed(root)) {
                store.add("mixed.pdf", repaired);
                verifyRetrieval(store.getSearchEngine());
                try {
                    store.replace("mixed.pdf", mapped("ABC", false, true));
                    throw new AssertionError("Legacy replacement was admitted");
                } catch (DocumentExtractionException error) {
                    check(error.reason().name().equals("PDF_LEGACY_FONT")
                            && Arrays.equals(repaired, store.getSearchEngine().getIndexedDocumentBytes("mixed.pdf")),
                            "Rejected replacement preserves original and publication");
                }
                check(store.getSearchEngine().searchPhrase(PHRASE).size() == 1, "Rejected replacement preserves phrase retrieval");
                store.replace("mixed.pdf", PdfTextExtractorTests.pdf("Replacement notice"));
                check(store.getSearchEngine().searchPhrase(PHRASE).isEmpty(), "Successful replacement removes old postings");
                store.replace("mixed.pdf", repaired);
            }
            try (var store = DocumentStore.openMixed(root)) {
                check(Arrays.equals(repaired, store.getSearchEngine().getIndexedDocumentBytes("mixed.pdf"))
                        && store.getSearchEngine().searchPhrase(PHRASE).size() == 1, "Reopen reproduces text and original bytes");
                store.delete("mixed.pdf");
                check(store.getSearchEngine().searchPhrase(PHRASE).isEmpty(), "Deletion removes repaired postings");
            }
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) { Files.delete(p); }
            }
        }
        System.out.println("PDF fidelity: total passed: " + passed + "; total failed: 0");
    }

    private static void verifyRetrieval(SearchEngine engine) {
        check(engine.search("বাংলা").size() == 1, "Bangla keyword");
        check(engine.searchPhrase("সে\u09beনার বাংলা").size() == 1, "Canonically equivalent Bangla phrase");
        check(engine.searchBoolean("সোনার AND Harbor").size() == 1, "Mixed Boolean retrieval");
        check(engine.searchClassical("সোনার বাংলা", ClassicalRetrieval.Mode.FUZZY, 1).hits().size() == 1, "Fuzzy retrieval over repaired words");
        check(engine.searchClassical("সোনা", ClassicalRetrieval.Mode.PREFIX, 1).hits().size() == 1, "Prefix retrieval");
        check(engine.searchClassical("নার", ClassicalRetrieval.Mode.SUBSTRING, 1).hits().size() == 1, "Substring retrieval");
        check(engine.searchPhrase("বাংলা সোনার").isEmpty() && engine.search("স").isEmpty(),
                "Reversed phrase and bogus fragments stay absent");
    }

    static byte[] mixedPdf() throws IOException { return mapped("LXAN B", false, false, true); }

    static void writeFixtures(Path root) throws IOException {
        Files.createDirectories(root);
        Files.write(root.resolve("mixed.pdf"), mixedPdf());
        Files.write(root.resolve("english.pdf"), PdfTextExtractorTests.pdf("English campus notice"));
        Files.write(root.resolve("replacement.pdf"), PdfTextExtractorTests.pdf("Replacement notice"));
        Files.write(root.resolve("image-only.pdf"), PdfTextExtractorTests.imagePdf(false));
        Files.write(root.resolve("legacy-control.pdf"), mapped("ABC", false, true));
    }

    static byte[] mapped(String source, boolean separate, boolean legacy) throws IOException {
        return mapped(source, separate, legacy, false);
    }

    private static byte[] mapped(String source, boolean separate, boolean legacy, boolean english) throws IOException {
        return PdfTextExtractorTests.fixture(doc -> {
            PDTrueTypeFont font;
            try (var data = PdfTextExtractorTests.fontData()) {
                font = PDTrueTypeFont.load(doc, data, WinAnsiEncoding.INSTANCE);
            }
            if (legacy) {
                font.getCOSObject().setName(COSName.BASE_FONT, "ABCDEF+SutonnyMJ-Regular");
            } else {
                var mapping = Map.of('L', "স", 'X', " ", 'A', "ো", 'N', "নার", 'B', "বাংলা", 'K', "র্", 'J', "ক", 'D', "ক্ষ");
                var cmap = new StringBuilder("/CIDInit /ProcSet findresource begin\n12 dict begin\nbegincmap\n"
                        + "/CIDSystemInfo << /Registry (Fixture) /Ordering (Text) /Supplement 0 >> def\n"
                        + "/CMapName /FixtureText def\n/CMapType 2 def\n1 begincodespacerange\n"
                        + "<00> <ff>\nendcodespacerange\n8 beginbfchar\n");
                mapping.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> cmap
                        .append("<").append(Integer.toHexString(entry.getKey())).append("> <")
                        .append(HexFormat.of().formatHex(entry.getValue().getBytes(StandardCharsets.UTF_16BE))).append(">\n"));
                cmap.append("endbfchar\nendcmap\nCMapName currentdict /CMap defineresource pop\nend\nend\n");
                var stream = new PDStream(doc);
                try (var output = stream.createOutputStream()) {
                    output.write(cmap.toString().getBytes(StandardCharsets.US_ASCII));
                }
                font.getCOSObject().setItem(COSName.TO_UNICODE, stream);
            }
            var page = new PDPage();
            doc.addPage(page);
            try (var content = new PDPageContentStream(doc, page)) {
                if (english) {
                    // Draw the second line first so text sorting stays part of the test.
                    try (var data = PdfTextExtractorTests.fontData()) {
                        PdfTextExtractorTests.writeAt(content,
                                PDTrueTypeFont.load(doc, data, WinAnsiEncoding.INSTANCE), 12, 48, 704, "Harbor registry");
                    }
                }
                PdfTextExtractorTests.writeAt(content, font, 12, 48, 740, separate ? source.substring(0, 2) : source);
                if (separate) { PdfTextExtractorTests.writeAt(content, font, 12, 48, 704, source.substring(2)); }
            }
        });
    }

    private static void rejects(String reason, byte[] bytes) throws Exception {
        try { PdfTextExtractor.extract(bytes); }
        catch (DocumentExtractionException error) {
            check(error.reason().name().equals(reason), "Reject " + reason);
            return;
        }
        throw new AssertionError("Expected " + reason);
    }

    private static void check(boolean condition, String label) {
        if (!condition) { throw new AssertionError(label); }
        passed++;
        System.out.println("PASS: " + label);
    }
}
