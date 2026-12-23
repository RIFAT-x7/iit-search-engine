import java.awt.Color;
import java.awt.Font;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.List;
import javax.imageio.ImageIO;

/** Reproducible synthetic printed text. OCR results require a real configured engine. */
public final class OcrEvaluation {
    private static final String EN = "Campus library notice\nThe reading room opens at nine.";
    private static final String BN = "বাংলা পাঠাগারের বিজ্ঞপ্তি\nসকাল নয়টায় পাঠকক্ষ খোলা হয়।";
    private static final String BOTH = EN + "\n" + BN;
    private record Sample(String filename, DocumentFormat format, String truth, String phrase) { }
    private static final List<Sample> SAMPLES = List.of(
            new Sample("english.png", DocumentFormat.PNG, EN, "Campus library notice"),
            new Sample("bangla.jpg", DocumentFormat.JPEG, BN, "বাংলা পাঠাগারের বিজ্ঞপ্তি"),
            new Sample("bilingual.png", DocumentFormat.PNG, BOTH, "The reading room"),
            new Sample("english-scan.pdf", DocumentFormat.PDF, EN, "Campus library notice"),
            new Sample("bangla-scan.pdf", DocumentFormat.PDF, BN, "বাংলা পাঠাগারের বিজ্ঞপ্তি"),
            new Sample("mixed-pages.pdf", DocumentFormat.PDF, "Campus\n" + BN, "বাংলা পাঠাগারের বিজ্ঞপ্তি"));

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[1]);
        if (args[0].equals("fixtures")) { generate(fixtures); return; }
        try (var service = OcrService.configured(System.getenv())) {
            if (service == null) {
                System.out.println("SKIP real Tesseract evaluation. Executable and traineddata are not configured.");
                System.exit(2);
                return;
            }
            service.probe();
            for (Sample sample : SAMPLES) {
                byte[] bytes = Files.readAllBytes(fixtures.resolve(sample.filename()));
                long start = System.nanoTime();
                var extracted = service.extract(sample.format(), bytes);
                double elapsed = (System.nanoTime() - start) / 1_000_000.0;
                String expected = normalize(sample.truth());
                String actual = normalize(extracted.text());
                var chars = expected.codePoints().mapToObj(Character::toString).toArray(String[]::new);
                var words = expected.split(" ");
                var engine = new SearchEngine();
                var candidate = engine.new Candidate();
                candidate.add(sample.filename(), sample.format(), bytes, extracted, 50_000);
                engine.publish(candidate.finish());
                boolean hit = !engine.searchPhrase(sample.phrase()).isEmpty();
                System.out.printf(java.util.Locale.ROOT,
                        "%s %s CER=%d/%d WER=%d/%d phrase=%s elapsedMs=%.2f%n",
                        sample.filename(), extracted.source(),
                        distance(chars, actual.codePoints().mapToObj(Character::toString).toArray(String[]::new)), chars.length,
                        distance(words, actual.split(" ")), words.length, hit, elapsed);
            }
            byte[] controlBytes = Files.readAllBytes(fixtures.resolve("native-control.pdf"));
            long directStart = System.nanoTime();
            PdfTextExtractor.extract(controlBytes);
            long directElapsed = System.nanoTime() - directStart;
            long workerStart = System.nanoTime();
            var control = service.extract(DocumentFormat.PDF, controlBytes);
            System.out.printf(java.util.Locale.ROOT, "native-control.pdf directMs=%.2f workerMs=%.2f%n",
                    directElapsed / 1e6, (System.nanoTime() - workerStart) / 1e6);
            if (!control.text().equals(PdfFidelityTests.MIXED) || control.source() != ExtractedDocument.Source.NATIVE) {
                throw new AssertionError("Native Unicode control changed");
            }
            try {
                service.extract(DocumentFormat.PNG, Files.readAllBytes(fixtures.resolve("blank.png")));
                throw new AssertionError("Blank image produced an OCR result");
            } catch (DocumentExtractionException failure) {
                if (failure.reason() != DocumentExtractionException.Reason.OCR_EMPTY) { throw failure; }
            }
        }
    }

    private static void generate(Path directory) throws Exception {
        Files.createDirectories(directory);
        var en = printed(EN);
        var bn = printed(BN);
        ImageIO.write(en, "png", directory.resolve("english.png").toFile());
        ImageIO.write(bn, "jpeg", directory.resolve("bangla.jpg").toFile());
        ImageIO.write(printed(BOTH), "png", directory.resolve("bilingual.png").toFile());
        ImageIO.write(printed(" "), "png", directory.resolve("blank.png").toFile());
        ImageIO.write(new BufferedImage(3501, 1, BufferedImage.TYPE_BYTE_GRAY), "png",
                directory.resolve("over-limit.png").toFile());
        Files.writeString(directory.resolve("invalid.png"), "This fixture is intentionally not a PNG.");
        Files.write(directory.resolve("english-scan.pdf"), OcrTests.scanPdf(false, 1, false, en));
        Files.write(directory.resolve("bangla-scan.pdf"), OcrTests.scanPdf(false, 1, false, bn));
        Files.write(directory.resolve("mixed-pages.pdf"), OcrTests.scanPdf(true, 1, false, bn));
        Files.write(directory.resolve("native-control.pdf"), PdfFidelityTests.mixedPdf());
        Files.write(directory.resolve("legacy-control.pdf"), PdfFidelityTests.mapped("ABC", false, true));
        Files.write(directory.resolve("ground-truth.txt"),
                SAMPLES.stream().map(sample -> sample.filename() + "\n" + sample.truth() + "\n").toList());
    }

    private static BufferedImage printed(String text) {
        Font font = Arrays.stream(java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().getAllFonts())
                .filter(f -> List.of("Noto Sans Bengali", "Nirmala UI").contains(f.getFamily())
                        && f.canDisplayUpTo(EN.replace("\n", "") + BN.replace("\n", "")) < 0)
                .findFirst().orElseThrow(() -> new IllegalStateException("Install a Bengali-capable Noto Sans Bengali or use installed Nirmala UI."))
                .deriveFont(50f);
        var lines = text.split("\n");
        var raster = new BufferedImage(1150, 110 + 76 * lines.length, BufferedImage.TYPE_BYTE_GRAY);
        var canvas = raster.createGraphics();
        try {
            canvas.setColor(Color.WHITE);
            canvas.fillRect(0, 0, raster.getWidth(), raster.getHeight());
            canvas.setColor(Color.BLACK);
            canvas.setFont(font);
            canvas.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            for (int i = 0; i < lines.length; i++) { canvas.drawString(lines[i], 48, 95 + i * 76); }
        } finally { canvas.dispose(); }
        return raster;
    }

    private static String normalize(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFC).replaceAll("(?U)\\s+", " ").strip();
    }

    private static int distance(String[] expected, String[] actual) {
        int[] previous = new int[actual.length + 1];
        int[] current = new int[actual.length + 1];
        for (int j = 0; j <= actual.length; j++) { previous[j] = j; }
        for (int i = 1; i <= expected.length; i++) {
            current[0] = i;
            for (int j = 1; j <= actual.length; j++) {
                current[j] = Math.min(Math.min(previous[j] + 1, current[j - 1] + 1),
                        previous[j - 1] + (expected[i - 1].equals(actual[j - 1]) ? 0 : 1));
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return previous[actual.length];
    }
}
