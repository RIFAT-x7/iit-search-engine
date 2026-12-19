import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSString;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.font.PDTrueTypeFont;
import org.apache.pdfbox.pdmodel.font.encoding.WinAnsiEncoding;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;

public class PdfTextExtractorTests {
    @FunctionalInterface
    private interface Fixture { void build(PDDocument document) throws IOException; }
    @FunctionalInterface
    private interface Check { void run() throws Exception; }

    private static int passed;
    private static int failed;

    public static void main(String[] args) {
        run("One page preserves words and explicit spaces", () -> equal("Alpha  Beta gamma", extract(pdf("Alpha  Beta gamma"))));
        run("Single-column text sorts by position across lines", PdfTextExtractorTests::singleColumn);
        run("Two pages have exactly two LF between them", () -> equal("Page one\n\nPage two", extract(pdf("Page one", "Page two"))));
        run("Blank pages before, between and after text are preserved", () ->
                equal("\n\nFirst\n\n\n\nSecond\n\n", extract(pdf(null, "First", null, "Second", null))));
        run("Repeated extraction is deterministic and does not mutate input", PdfTextExtractorTests::determinism);
        run("Embedded Unicode font preserves mixed and Unicode-only text", PdfTextExtractorTests::unicodeText);
        run("Multi-column fixture reports position-sorted reading order", PdfTextExtractorTests::columns);
        run("ToUnicode mapping is preserved", () -> equal("a\u0301", extract(mappedPdf("a\u0301", 1, 1))));
        run("Positional tokens preserve stop words and cross page boundaries", PdfTextExtractorTests::tokenContinuity);

        run("Null input", () -> rejects(DocumentExtractionException.Reason.INVALID_PDF, () -> extract(null)));
        run("Empty and arbitrary non-PDF input", () -> {
            rejects(DocumentExtractionException.Reason.INVALID_PDF, () -> extract(new byte[0]));
            rejects(DocumentExtractionException.Reason.INVALID_PDF, () -> extract(new byte[] {1, 2, 3, 4}));
        });
        run("TXT masquerade, displaced header and unsupported header version", PdfTextExtractorTests::headerValidation);
        run("Header-only document fails strict parsing", () -> rejects(DocumentExtractionException.Reason.INVALID_PDF,
                () -> extract(ascii("%PDF-1.7\n"))));
        run("Broken startxref marker fails strict parsing", PdfTextExtractorTests::structuralCorruption);
        run("Invalid or external page content is rejected", PdfTextExtractorTests::invalidPageContents);
        run("A bad text operator after readable content fails the entire extraction", PdfTextExtractorTests::lateFailure);
        run("Blank and whitespace-only pages contain no meaningful text", () -> {
            rejects(DocumentExtractionException.Reason.NO_MEANINGFUL_TEXT, () -> extract(pdf((String) null)));
            rejects(DocumentExtractionException.Reason.NO_MEANINGFUL_TEXT, () -> extract(pdf("    ")));
        });
        run("Format controls and replacement-only mappings have no meaningful text", PdfTextExtractorTests::meaninglessMappings);
        run("Image-only pages have no text and mixed pages return only native text", PdfTextExtractorTests::imageAndText);

        run("Non-empty user password is rejected", () -> rejects(DocumentExtractionException.Reason.ENCRYPTED_OR_RESTRICTED,
                () -> extract(protectedPdf("fixture-user", true))));
        run("Empty user password and owner restriction are rejected", () -> {
            rejects(DocumentExtractionException.Reason.ENCRYPTED_OR_RESTRICTED, () -> extract(protectedPdf("", true)));
            rejects(DocumentExtractionException.Reason.ENCRYPTED_OR_RESTRICTED, () -> extract(protectedPdf("", false)));
        });
        run("Verified Apache public-key encrypted PDF is rejected without optional providers", PdfTextExtractorTests::publicKey);
        run("Unsupported encryption handler is rejected before selection", PdfTextExtractorTests::unsupportedEncryption);

        run("A valid document at 1 MiB is accepted and one extra byte is rejected", PdfTextExtractorTests::inputLimit);
        run("50 physical pages are accepted and 51 are rejected", PdfTextExtractorTests::pageLimit);
        run("Canonical writer accepts the exact UTF-16 limit and rejects one more unit", PdfTextExtractorTests::writerLimit);
        run("Canonical writer normalizes CRLF, BOM and controls across writes", PdfTextExtractorTests::writerNormalization);
        run("Canonical writer rejects NUL and unpaired surrogates", PdfTextExtractorTests::writerInvalidCharacters);
        run("Text beyond the writer limit fails end to end", PdfTextExtractorTests::documentTextLimit);
        run("Exactly 50,000 stop-word positions pass and one extra fails", PdfTextExtractorTests::tokenLimit);
        run("Repeated failures and successes release handles and leave no scratch beside the fixture", PdfTextExtractorTests::cleanup);
        run("Measure warmed ordinary PDF extraction", PdfTextExtractorTests::measureOrdinaryPdfs);

        System.out.println("PDF extraction: total passed: " + passed + "; total failed: " + failed + "; total skipped: 0");
        if (failed != 0) { System.exit(1); }
    }

    private static void run(String name, Check check) {
        try {
            check.run();
            passed++;
            System.out.println("PASS: " + name);
        } catch (Exception | AssertionError error) {
            failed++;
            System.out.println("FAIL: " + name);
            error.printStackTrace(System.out);
        }
    }

    private static String extract(byte[] bytes) throws DocumentExtractionException {
        return PdfTextExtractor.extract(bytes);
    }

    private static void rejects(DocumentExtractionException.Reason expected, Check check) throws Exception {
        try {
            check.run();
            throw new AssertionError("Expected rejection: " + expected);
        } catch (DocumentExtractionException error) {
            equal(expected, error.reason());
            equal(null, error.getCause());
            equal(0, error.getSuppressed().length);
        }
    }

    private static void equal(Object expected, Object actual) {
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError("Expected [" + expected + "] but got [" + actual + "]");
        }
    }

    private static byte[] ascii(String text) { return text.getBytes(StandardCharsets.US_ASCII); }

    private static InputStream fontData() throws IOException {
        InputStream font = PDDocument.class.getResourceAsStream("/org/apache/pdfbox/resources/ttf/LiberationSans-Regular.ttf");
        if (font == null) { throw new IOException("Bundled Liberation Sans is missing"); }
        return font;
    }

    private static PDFont regularFont(PDDocument doc) throws IOException {
        try (InputStream font = fontData()) { return PDType0Font.load(doc, font); }
    }

    private static byte[] fixture(Fixture fixture) throws IOException {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            fixture.build(doc);
            doc.save(bytes);
            return bytes.toByteArray();
        }
    }

    static byte[] pdf(String... pages) throws IOException {
        return fixture(doc -> {
            PDFont font = regularFont(doc);
            for (String page : pages) { addPage(doc, font, page); }
        });
    }

    private static void addPage(PDDocument doc, PDFont font, String text) throws IOException {
        PDPage page = new PDPage();
        doc.addPage(page);
        if (text != null) {
            try (PDPageContentStream content = new PDPageContentStream(doc, page)) {
                writeAt(content, font, 12, 48, 740, text);
            }
        }
    }

    private static void writeAt(PDPageContentStream content, PDFont font, int size, int x, int y, String text) throws IOException {
        content.beginText();
        content.setFont(font, size);
        content.newLineAtOffset(x, y);
        content.showText(text);
        content.endText();
    }

    private static void singleColumn() throws Exception {
        byte[] bytes = fixture(doc -> {
            PDPage page = new PDPage();
            doc.addPage(page);
            PDFont font = regularFont(doc);
            try (PDPageContentStream content = new PDPageContentStream(doc, page)) {
                writeAt(content, font, 12, 48, 700, "Second line");
                writeAt(content, font, 12, 48, 740, "First line");
            }
        });
        equal("First line\nSecond line", extract(bytes));
    }

    private static void determinism() throws Exception {
        byte[] original = pdf("alpha", "beta");
        byte[] copy = original.clone();
        for (int run = 0; run < 5; run++) { equal("alpha\n\nbeta", extract(original)); }
        equal(true, Arrays.equals(copy, original));
    }

    private static void unicodeText() throws Exception {
        byte[] bytes = fixture(doc -> {
            PDFont font = regularFont(doc);
            addPage(doc, font, "Caf\u00e9 \u03a9 \u20ac");
            addPage(doc, font, "\u03a9\u03b2");
        });
        equal("Caf\u00e9 \u03a9 \u20ac\n\n\u03a9\u03b2", extract(bytes));
        equal(List.of("\u03c9\u03b2"), new TextProcessor().tokenize(extract(mappedPdf("\u03a9\u03b2", 1, 1))));
    }

    private static void columns() throws Exception {
        byte[] bytes = fixture(doc -> {
            PDPage page = new PDPage();
            doc.addPage(page);
            PDFont font = regularFont(doc);
            try (PDPageContentStream content = new PDPageContentStream(doc, page)) {
                writeAt(content, font, 12, 320, 740, "Right top");
                writeAt(content, font, 12, 320, 720, "Right bottom");
                writeAt(content, font, 12, 48, 740, "Left top");
                writeAt(content, font, 12, 48, 720, "Left bottom");
            }
        });
        String actual = extract(bytes);
        equal("Left top Right top\nLeft bottom Right bottom", actual);
        System.out.println("Two columns: " + actual.replace("\n", " | "));
    }

    private static void tokenContinuity() throws Exception {
        String text = extract(pdf("alpha and", "beta with gamma"));
        TextProcessor processor = new TextProcessor();
        List<String> positions = processor.tokenize(text);
        equal(List.of("alpha", "and", "beta", "with", "gamma"), positions);
        equal(List.of("and", "beta"), positions.subList(1, 3));
        equal(List.of("alpha", "beta", "gamma"), processor.process(text));
    }

    private static void headerValidation() throws Exception {
        for (String input : List.of("ordinary TXT file named example.pdf", " %PDF-1.7\n", "%PDF-9.9\n", "%PDF-1.7 extra\n")) {
            rejects(DocumentExtractionException.Reason.INVALID_PDF, () -> extract(ascii(input)));
        }
    }

    private static void structuralCorruption() throws Exception {
        byte[] original = pdf("readable fixture");
        String serialized = new String(original, StandardCharsets.ISO_8859_1);
        int marker = serialized.lastIndexOf("startxref");
        if (marker < 0) { throw new AssertionError("Fixture is missing startxref"); }
        original[marker] = 'X';
        rejects(DocumentExtractionException.Reason.INVALID_PDF, () -> extract(original));
    }

    private static void lateFailure() throws Exception {
        byte[] bytes = fixture(doc -> {
            addPage(doc, regularFont(doc), "Readable first page");
            PDPage second = new PDPage();
            doc.addPage(second);
            PDStream invalid = new PDStream(doc);
            try (var stream = invalid.createOutputStream()) { stream.write(ascii("BT Tf ET\n")); }
            second.setContents(invalid);
        });
        rejects(DocumentExtractionException.Reason.PARSER_FAILURE, () -> extract(bytes));
    }

    private static void invalidPageContents() throws Exception {
        byte[] bytes = fixture(doc -> {
            addPage(doc, regularFont(doc), "Readable page");
            PDPage invalid = new PDPage();
            invalid.getCOSObject().setItem(COSName.CONTENTS, COSName.getPDFName("NotAStream"));
            doc.addPage(invalid);
        });
        rejects(DocumentExtractionException.Reason.INVALID_PDF, () -> extract(bytes));
        byte[] external = fixture(doc -> {
            addPage(doc, regularFont(doc), "Readable page");
            doc.getPage(0).getCOSObject().getCOSStream(COSName.CONTENTS)
                    .setItem(COSName.F, new COSString("unopened-fixture.txt"));
        });
        rejects(DocumentExtractionException.Reason.INVALID_PDF, () -> extract(external));
    }

    private static void meaninglessMappings() throws Exception {
        for (String mapping : List.of("\u200b", "\ufffd", "\ufeff", "\u0001")) {
            rejects(DocumentExtractionException.Reason.NO_MEANINGFUL_TEXT, () -> extract(mappedPdf(mapping, 1, 1)));
        }
        rejects(DocumentExtractionException.Reason.INVALID_PDF, () -> extract(mappedPdf("\u0000", 1, 1)));
    }

    private static byte[] mappedPdf(String text, int rows, int glyphsPerRow) throws IOException {
        return fixture(doc -> {
            PDFont font;
            try (InputStream fontBytes = fontData()) {
                font = PDTrueTypeFont.load(doc, fontBytes, WinAnsiEncoding.INSTANCE);
            }
            PDStream toUnicode = new PDStream(doc);
            String hex = HexFormat.of().formatHex(text.getBytes(StandardCharsets.UTF_16BE));
            String map = "/CIDInit /ProcSet findresource begin\n12 dict begin\nbegincmap\n"
                    + "/CIDSystemInfo << /Registry (Fixture) /Ordering (Text) /Supplement 0 >> def\n"
                    + "/CMapName /FixtureText def\n/CMapType 2 def\n1 begincodespacerange\n<00> <ff>\nendcodespacerange\n"
                    + "1 beginbfchar\n<58> <" + hex + ">\nendbfchar\nendcmap\n"
                    + "CMapName currentdict /CMap defineresource pop\nend\nend\n";
            try (var stream = toUnicode.createOutputStream()) { stream.write(ascii(map)); }
            font.getCOSObject().setItem(COSName.TO_UNICODE, toUnicode);
            PDPage page = new PDPage();
            doc.addPage(page);
            try (PDPageContentStream content = new PDPageContentStream(doc, page)) {
                for (int row = 0; row < rows; row++) {
                    writeAt(content, font, 6, 48, 740 - row * 12, "X".repeat(glyphsPerRow));
                }
            }
        });
    }

    private static void imageAndText() throws Exception {
        rejects(DocumentExtractionException.Reason.NO_MEANINGFUL_TEXT, () -> extract(imagePdf(false)));
        equal("Native text", extract(imagePdf(true)));
    }

    private static byte[] imagePdf(boolean withText) throws IOException {
        return fixture(doc -> {
            PDPage page = new PDPage();
            doc.addPage(page);
            BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_BYTE_GRAY);
            try (PDPageContentStream content = new PDPageContentStream(doc, page)) {
                content.drawImage(LosslessFactory.createFromImage(doc, image), 50, 500);
                if (withText) { writeAt(content, regularFont(doc), 12, 48, 740, "Native text"); }
            }
        });
    }

    private static byte[] protectedPdf(String userPassword, boolean canExtract) throws IOException {
        return fixture(doc -> {
            addPage(doc, regularFont(doc), "Encrypted fixture");
            AccessPermission access = new AccessPermission();
            access.setCanExtractContent(canExtract);
            StandardProtectionPolicy policy = new StandardProtectionPolicy("fixture-owner", userPassword, access);
            policy.setEncryptionKeyLength(128);
            policy.setPreferAES(true);
            doc.protect(policy);
        });
    }

    private static void publicKey() throws Exception {
        byte[] bytes = publicKeyFixture();
        String hash = HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        equal("4c9633e68c8a6ece14bc79ae997d44b24868d38d2beea182314807b51d925b7b", hash);
        rejects(DocumentExtractionException.Reason.ENCRYPTED_OR_RESTRICTED, () -> extract(bytes));
    }

    private static byte[] publicKeyFixture() throws IOException {
        return Files.readAllBytes(Path.of("tests", "fixtures", "pdf", "AESkeylength128.pdf"));
    }

    private static void unsupportedEncryption() throws Exception {
        byte[] bytes = publicKeyFixture();
        int offset = new String(bytes, StandardCharsets.ISO_8859_1).indexOf("/Filter/Adobe.PubSec");
        if (offset < 0) { throw new AssertionError("Fixture is missing the public-key handler"); }
        byte[] replacement = ascii("/Filter/Fixture.Kind");
        System.arraycopy(replacement, 0, bytes, offset, replacement.length);
        rejects(DocumentExtractionException.Reason.ENCRYPTED_OR_RESTRICTED, () -> extract(bytes));
    }

    static byte[] exactLimitPdf() throws IOException {
        int padding = 1_040_000;
        byte[] sample = paddedPdf(padding);
        byte[] near = paddedPdf(padding + PdfTextExtractor.MAX_INPUT_BYTES - sample.length - 64);
        int gap = PdfTextExtractor.MAX_INPUT_BYTES - near.length;
        // The compressed cross-reference length can vary with object offsets.
        if (gap < 0 || gap > 128) { throw new AssertionError("Unexpected padding gap: " + gap); }
        byte[] exact = Arrays.copyOf(near, PdfTextExtractor.MAX_INPUT_BYTES);
        Arrays.fill(exact, near.length, exact.length, (byte) '\n');
        return exact;
    }

    private static void inputLimit() throws Exception {
        byte[] exact = exactLimitPdf();
        equal("Within byte limit", extract(exact));
        byte[] oneMore = Arrays.copyOf(exact, exact.length + 1);
        rejects(DocumentExtractionException.Reason.INPUT_LIMIT, () -> extract(oneMore));
    }

    private static byte[] paddedPdf(int bytes) throws IOException {
        return fixture(doc -> {
            addPage(doc, regularFont(doc), "Within byte limit");
            PDStream padding = new PDStream(doc);
            try (var stream = padding.createOutputStream()) { stream.write(new byte[bytes]); }
            doc.getDocumentCatalog().getCOSObject().setItem(COSName.getPDFName("FixturePadding"), padding);
        });
    }

    private static void pageLimit() throws Exception {
        String[] pages = new String[PdfTextExtractor.MAX_PAGES];
        pages[0] = "First";
        pages[pages.length - 1] = "Last";
        equal("First" + "\n\n".repeat(pages.length - 1) + "Last", extract(pdf(pages)));
        rejects(DocumentExtractionException.Reason.PAGE_LIMIT, () -> extract(pdf(Arrays.copyOf(pages, pages.length + 1))));
    }

    private static void writerLimit() throws Exception {
        try (var writer = new PdfTextExtractor.CanonicalWriter()) {
            String text = "x".repeat(PdfTextExtractor.MAX_TEXT_UNITS - 2);
            writer.write(text);
            writer.write('\ud83d');
            writer.write(new char[] {'\ude00'});
            equal(PdfTextExtractor.MAX_TEXT_UNITS, writer.finish().length());
            rejects(DocumentExtractionException.Reason.TEXT_LIMIT, () -> writer.write('x'));
        }
    }

    private static void writerNormalization() throws Exception {
        try (var writer = new PdfTextExtractor.CanonicalWriter()) {
            writer.write("\ufeffAlpha\r");
            writer.write(new char[] {'\n', 'B', '\t', 'C', '\u0001', 'D', '\r'});
            writer.endPage();
            writer.write("\n\n");
            writer.write("E  F\u0085G\u2028H\u2029I");
            equal("Alpha\nB C D\n\n\nE  F\nG\nH\nI", writer.finish());
        }
    }

    private static void writerInvalidCharacters() throws Exception {
        for (char invalid : new char[] {0, '\ude00'}) {
            try (var writer = new PdfTextExtractor.CanonicalWriter()) {
                rejects(DocumentExtractionException.Reason.INVALID_PDF, () -> writer.write(invalid));
            }
        }
        try (var writer = new PdfTextExtractor.CanonicalWriter()) {
            writer.write('\ud83d');
            rejects(DocumentExtractionException.Reason.INVALID_PDF, writer::finish);
        }
    }

    private static void documentTextLimit() throws Exception {
        byte[] bytes = mappedPdf("x".repeat(40), 51, 100);
        rejects(DocumentExtractionException.Reason.TEXT_LIMIT, () -> extract(bytes));
        equal("Clean after limit failure", extract(pdf("Clean after limit failure")));
    }

    private static void tokenLimit() throws Exception {
        String exact = extract(tokenPdf(false));
        TextProcessor processor = new TextProcessor();
        equal(PdfTextExtractor.MAX_TOKEN_POSITIONS, processor.tokenize(exact).size());
        equal(List.of(), processor.process(exact));
        rejects(DocumentExtractionException.Reason.TOKEN_LIMIT, () -> extract(tokenPdf(true)));
    }

    private static byte[] tokenPdf(boolean extra) throws IOException {
        return fixture(doc -> {
            PDFont font = regularFont(doc);
            String row = "a ".repeat(99) + "a";
            for (int pageNumber = 0; pageNumber < 10; pageNumber++) {
                PDPage page = new PDPage();
                doc.addPage(page);
                try (PDPageContentStream content = new PDPageContentStream(doc, page)) {
                    for (int line = 0; line < 50; line++) {
                        writeAt(content, font, 6, 48, 740 - line * 12, row);
                    }
                    if (extra && pageNumber == 9) { writeAt(content, font, 6, 48, 140, "a"); }
                }
            }
        });
    }

    private static void cleanup() throws Exception {
        Path directory = Files.createTempDirectory("iit-pdf-extraction-");
        Path original = directory.resolve("input.pdf");
        Path renamed = directory.resolve("renamed.pdf");
        byte[] invalid = ascii("%PDF-1.7\n");
        byte[] before = invalid.clone();
        try {
            Files.write(original, pdf("Independent result"));
            for (int run = 0; run < 10; run++) {
                rejects(DocumentExtractionException.Reason.INVALID_PDF, () -> extract(invalid));
                equal("Independent result", extract(Files.readAllBytes(original)));
            }
            equal(true, Arrays.equals(before, invalid));
            Files.move(original, renamed);
            Files.delete(renamed);
            try (var files = Files.list(directory)) { equal(0L, files.count()); }
        } finally {
            Files.deleteIfExists(original);
            Files.deleteIfExists(renamed);
            Files.delete(directory);
        }
    }

    private static void measureOrdinaryPdfs() throws Exception {
        measure("one page", pdf("Introduction to information retrieval"));
        byte[] pages = fixture(doc -> {
            PDFont font = regularFont(doc);
            for (int pageNumber = 1; pageNumber <= 8; pageNumber++) {
                PDPage page = new PDPage();
                doc.addPage(page);
                try (PDPageContentStream content = new PDPageContentStream(doc, page)) {
                    for (int row = 0; row < 24; row++) {
                        writeAt(content, font, 12, 48, 740 - 18 * row,
                                "Page " + pageNumber + ", line " + (row + 1) + " - Information retrieval notes");
                    }
                }
            }
        });
        measure("eight pages, 192 lines", pages);
    }

    private static void measure(String label, byte[] bytes) throws Exception {
        String expected = extract(bytes);
        List<MemoryPoolMXBean> pools = ManagementFactory.getMemoryPoolMXBeans().stream()
                .filter(pool -> pool.getType() == MemoryType.HEAP).toList();
        pools.forEach(MemoryPoolMXBean::resetPeakUsage);
        long before = pools.stream().mapToLong(pool -> pool.getPeakUsage().getUsed()).sum();
        long time = System.nanoTime();
        String actual = extract(bytes);
        double elapsedMs = (System.nanoTime() - time) / 1_000_000.0;
        long high = pools.stream().mapToLong(pool -> pool.getPeakUsage().getUsed()).sum();
        equal(expected, actual);
        System.out.printf(java.util.Locale.ROOT,
                "MEASURE %s: %,d bytes, %,d UTF-16 units, %.2f ms, heap-pool peak delta %.2f MiB, max heap %d MiB%n",
                label, bytes.length, actual.length(), elapsedMs, (high - before) / (1024.0 * 1024),
                Runtime.getRuntime().maxMemory() / (1024 * 1024));
    }
}
