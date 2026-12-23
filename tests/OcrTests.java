import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;

public final class OcrTests {
    private static int passed;
    static final String WORDS = "বাংলা পাঠাগার campus notice";

    public static void main(String[] args) throws Exception {
        if (args.length > 0) { processFixture(args[0]); return; }
        check(OcrService.configured(Map.of()) == null, "OCR is optional");
        check(TesseractEngine.isSupportedVersion("tesseract v5.4.0.20240606\n")
                        && TesseractEngine.isSupportedVersion("tesseract 5.5.0\n")
                        && !TesseractEngine.isSupportedVersion("tesseract v4.1.0\n"),
                "Windows and Linux Tesseract 5 version strings accepted");
        rejects("OCR_UNAVAILABLE", () -> TesseractEngine.Config.validate("relative.exe", null));
        rejects("OCR_MODELS", () -> TesseractEngine.Config.validate(javaExecutable(), null));
        AtomicInteger calls = new AtomicInteger();
        OcrEngine recognizer = image -> { calls.incrementAndGet(); return WORDS; };
        var nativePdf = PdfTextExtractor.extractManaged(PdfFidelityTests.mixedPdf(), new PdfOcr(recognizer));
        check(nativePdf.source() == ExtractedDocument.Source.NATIVE
                && nativePdf.text().equals(PdfFidelityTests.MIXED) && calls.get() == 0, "Native repaired PDF skips OCR");
        var mixed = PdfTextExtractor.extractManaged(scanPdf(true, 1, true), new PdfOcr(recognizer));
        check(mixed.source() == ExtractedDocument.Source.MIXED
                && mixed.text().equals("Campus\n\f\n\n\f\n" + WORDS) && calls.get() == 1,
                "Mixed pages preserve native, blank and recognized page order");
        var scanned = PdfTextExtractor.extractManaged(scanPdf(false, 1, false), new PdfOcr(recognizer));
        check(scanned.source() == ExtractedDocument.Source.OCR && scanned.text().equals(WORDS), "Scanned PDF routes once");
        rejects("OCR_LIMIT", () -> PdfTextExtractor.extractManaged(scanPdf(false, 4, false), new PdfOcr(recognizer)));
        rejects("OCR_EMPTY", () -> PdfTextExtractor.extractManaged(scanPdf(true, 1, false), new PdfOcr(image -> "  . ")));
        rejects("OCR_TIMEOUT", () -> PdfTextExtractor.extractManaged(scanPdf(true, 1, false), new PdfOcr(image -> {
            throw OcrWorker.error("OCR_TIMEOUT");
        })));
        rejects("PDF_LEGACY_FONT", () -> PdfTextExtractor.extractManaged(PdfFidelityTests.mapped("ABC", false, true), new PdfOcr(recognizer)));
        rejects("NO_MEANINGFUL_TEXT", () -> PdfTextExtractor.extractManaged(PdfTextExtractorTests.pdf((String) null), new PdfOcr(recognizer)));
        rejects("OCR_UNAVAILABLE", () -> PdfTextExtractor.extractManaged(scanPdf(true, 1, false), null));
        byte[] png = image("png", 20, 20);
        byte[] jpg = image("jpeg", 20, 20);
        check(OcrWorker.image(DocumentFormat.PNG, png, recognizer).text().equals(WORDS)
                && OcrWorker.image(DocumentFormat.JPEG, jpg, recognizer).source() == ExtractedDocument.Source.OCR,
                "PNG and JPEG decoded and routed");
        rejects("OCR_IMAGE", () -> OcrWorker.image(DocumentFormat.PNG, jpg, recognizer));
        rejects("OCR_IMAGE", () -> OcrWorker.image(DocumentFormat.PNG, new byte[]{1}, recognizer));
        rejects("OCR_LIMIT", () -> OcrWorker.image(DocumentFormat.PNG, image("png", 3501, 1), recognizer));
        rejects("OCR_LIMIT", () -> OcrWorker.image(DocumentFormat.PNG, new byte[OcrWorker.INPUT + 1], recognizer));
        rejects("OCR_LIMIT", () -> OcrWorker.checked("a ".repeat(50_001), ExtractedDocument.Source.OCR));

        var root = Files.createTempDirectory("iit-ocr-store-");
        try {
            var input = scanPdf(true, 1, false);
            try (var store = DocumentStore.openWithOcr(root, null, OCR_DOUBLE)) {
                store.add("picture.png", png);
                store.add("picture.jpg", jpg);
                store.add("pages.pdf", input);
                var engine = store.getSearchEngine();
                check(engine.search("পাঠাগার").size() == 3 && engine.searchPhrase("বাংলা পাঠাগার").size() == 3
                        && engine.searchBoolean("বাংলা AND campus").size() == 3, "OCR retrieval uses normal indexes");
                check(engine.searchPhrase("Campus বাংলা").isEmpty(), "Phrase cannot cross an OCR page boundary");
                check(engine.searchClassical("পাঠাগ", ClassicalRetrieval.Mode.PREFIX, null).hits().size() == 3
                        && engine.searchClassical("গার", ClassicalRetrieval.Mode.SUBSTRING, null).hits().size() == 3
                        && engine.searchClassical("campuz", ClassicalRetrieval.Mode.FUZZY, null).hits().size() == 3,
                        "OCR text supports prefix, substring and fuzzy");
                rejects("OCR_IMAGE", () -> store.replace("picture.png", jpg));
                check(Arrays.equals(png, engine.getIndexedDocumentBytes("picture.png")), "Failed replacement retains original");
                var replacement = image("png", 21, 21);
                store.replace("picture.png", replacement);
                check(Arrays.equals(replacement, engine.getIndexedDocumentBytes("picture.png")), "Successful replacement publishes new bytes");
                store.delete("picture.jpg");
            }
            rejects("OCR_UNAVAILABLE", () -> { try (var ignored = DocumentStore.openMixed(root)) { } });
            check(Arrays.equals(input, Files.readAllBytes(root.resolve("pages.pdf"))), "Unavailable engine leaves originals intact");
            try (var reopened = DocumentStore.openWithOcr(root, null, OCR_DOUBLE)) {
                check(reopened.getSearchEngine().searchPhrase("বাংলা পাঠাগার").size() == 2, "Restart re-extracts and preserves deletion");
            }
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) { Files.delete(path); }
            }
        }
        processTests();
        serviceTests();
        System.out.println("OCR orchestration: total passed: " + passed + "; total failed: 0");
    }

    static final DocumentOcr OCR_DOUBLE = (format, bytes) -> format == DocumentFormat.PDF
            ? PdfTextExtractor.extractManaged(bytes, new PdfOcr(image -> WORDS))
            : OcrWorker.image(format, bytes, image -> WORDS);

    static byte[] image(String format, int width, int height) throws IOException {
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), format, bytes);
        return bytes.toByteArray();
    }

    static byte[] scanPdf(boolean nativeFirst, int count, boolean blank) throws IOException {
        return scanPdf(nativeFirst, count, blank, new BufferedImage(40, 40, BufferedImage.TYPE_BYTE_GRAY));
    }

    static byte[] scanPdf(boolean nativeFirst, int count, boolean blank, BufferedImage raster) throws IOException {
        return PdfTextExtractorTests.fixture(doc -> {
            if (nativeFirst) {
                var page = new PDPage();
                doc.addPage(page);
                try (var data = PdfTextExtractorTests.fontData(); var stream = new PDPageContentStream(doc, page)) {
                    PdfTextExtractorTests.writeAt(stream, PDType0Font.load(doc, data), 12, 48, 740, "Campus");
                }
            }
            if (blank) { doc.addPage(new PDPage()); }
            var image = LosslessFactory.createFromImage(doc, raster);
            for (int i = 0; i < count; i++) {
                var page = new PDPage();
                doc.addPage(page);
                try (var stream = new PDPageContentStream(doc, page)) {
                    float scale = Math.min(520f / raster.getWidth(), 680f / raster.getHeight());
                    float height = raster.getHeight() * scale;
                    stream.drawImage(image, 40, 740 - height, raster.getWidth() * scale, height);
                }
            }
        });
    }

    private static void processFixture(String mode) throws InterruptedException {
        switch (mode) {
            case "sleep" -> Thread.sleep(60_000);
            case "output" -> System.out.print("x".repeat(90_000));
            case "error" -> System.err.print("x".repeat(90_000));
            default -> System.exit(17);
        }
    }

    private static String javaExecutable() {
        return Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toString();
    }

    private static Process child(String mode) throws IOException {
        return new ProcessBuilder(javaExecutable(), "-XX:-UsePerfData", "-cp",
                System.getProperty("java.class.path"), "OcrTests", mode).start();
    }

    private static void processTests() throws Exception {
        check(OcrProcess.read(child("failure"), 3, 10).exit() == 17, "Process failure exit captured");
        for (String mode : new String[]{"output", "error", "sleep"}) {
            var process = child(mode);
            rejects(mode.equals("sleep") ? "OCR_TIMEOUT" : "OCR_LIMIT", () -> OcrProcess.read(process, 1, 1024));
            check(!process.isAlive(), "Owned child terminated after " + mode);
        }
        var process = child("sleep");
        var cancelled = new java.util.concurrent.FutureTask<Boolean>(() -> {
            Thread.currentThread().interrupt();
            try { OcrProcess.read(process, 3, 100); }
            catch (DocumentExtractionException failure) {
                return failure.reason().name().equals("OCR_FAILED") && Thread.currentThread().isInterrupted();
            }
            return false;
        });
        Thread.startVirtualThread(cancelled);
        check(cancelled.get() && process.waitFor(2, java.util.concurrent.TimeUnit.SECONDS),
                "Interrupted extraction terminates its child and restores the interrupt");
    }

    private static void serviceTests() throws Exception {
        var started = new java.util.concurrent.CountDownLatch(1);
        var directory = new java.util.concurrent.atomic.AtomicReference<Path>();
        var ownership = new java.util.concurrent.atomic.AtomicReference<Process>();
        Path executable = Path.of(javaExecutable());
        try (var service = new OcrService(new TesseractEngine.Config(executable, executable.getParent()), builder -> {
            directory.set(builder.directory().toPath());
            Process owned = child("sleep");
            ownership.set(owned);
            started.countDown();
            return owned;
        })) {
            var operation = new java.util.concurrent.FutureTask<Boolean>(() -> {
                try { service.extract(DocumentFormat.PNG, new byte[]{1}); }
                catch (DocumentExtractionException failure) { return failure.reason().name().equals("OCR_FAILED"); }
                return false;
            });
            Thread.startVirtualThread(operation);
            check(started.await(5, java.util.concurrent.TimeUnit.SECONDS), "Owned worker started");
            rejects("OCR_BUSY", () -> service.extract(DocumentFormat.PNG, new byte[]{1}));
            service.close();
            check(operation.get(5, java.util.concurrent.TimeUnit.SECONDS) && !ownership.get().isAlive(),
                    "Closing service stops its worker");
            check(!Files.exists(directory.get()), "Cancelled worker directory and input removed");
            rejects("OCR_UNAVAILABLE", () -> service.extract(DocumentFormat.PNG, new byte[]{1}));
        }
    }

    private interface Check { void run() throws Exception; }

    static void rejects(String reason, Check action) throws Exception {
        try { action.run(); }
        catch (DocumentExtractionException failure) {
            check(failure.reason().name().equals(reason), "Reject " + reason + " (actual " + failure.reason() + ")");
            return;
        }
        throw new AssertionError("Expected " + reason);
    }

    static void check(boolean valid, String label) {
        if (!valid) { throw new AssertionError(label); }
        passed++;
        System.out.println("PASS: " + label);
    }
}
