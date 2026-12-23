import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;

/** Disposable JVM entry point for OCR-enabled requests. */
public final class OcrWorker {
    static final int DPI = 200;
    static final int INPUT = 1_048_576;
    static final int RESPONSE = 4 * PdfTextExtractor.MAX_TEXT_UNITS + 128;

    public static void main(String[] args) throws IOException {
        ImageIO.setUseCache(false);
        var response = new DataOutputStream(System.out);
        try {
            var directory = Path.of("").toAbsolutePath();
            var config = TesseractEngine.Config.validate(args[1], args[2]);
            if (args[0].equals("probe")) {
                config.probe(directory);
                var blank = new BufferedImage(128, 128, BufferedImage.TYPE_BYTE_GRAY);
                var canvas = blank.createGraphics();
                try {
                    canvas.setColor(Color.WHITE);
                    canvas.fillRect(0, 0, 128, 128);
                } finally { canvas.dispose(); }
                new TesseractEngine(config, directory).recognize(blank);
                reply(response, ExtractedDocument.nativeText(""));
                return;
            }
            byte[] input = System.in.readNBytes(INPUT + 1);
            if (input.length > INPUT) { throw error("OCR_LIMIT"); }
            var engine = new TesseractEngine(config, directory);
            var format = DocumentFormat.valueOf(args[0]);
            reply(response, format == DocumentFormat.PDF
                    ? PdfTextExtractor.extractManaged(input, new PdfOcr(engine)) : image(format, input, engine));
        } catch (DocumentExtractionException failure) {
            response.writeUTF(failure.reason().name());
        } catch (IOException | RuntimeException failure) {
            response.writeUTF("OCR_FAILED");
        }
        response.flush();
    }

    private static void reply(DataOutputStream response, ExtractedDocument result) throws IOException {
        response.writeUTF("OK");
        response.writeUTF(result.source().name());
        response.write(result.text().getBytes(StandardCharsets.UTF_8));
        response.flush();
    }

    static ExtractedDocument image(DocumentFormat format, byte[] bytes, OcrEngine engine) throws IOException {
        if (!format.image()) { throw error("OCR_IMAGE"); }
        if (bytes.length > INPUT) { throw error("OCR_LIMIT"); }
        byte[] end = format == DocumentFormat.PNG
                ? new byte[]{0, 0, 0, 0, 73, 69, 78, 68, (byte) 174, 66, 96, (byte) 130}
                : new byte[]{(byte) 255, (byte) 217};
        if (bytes.length <= end.length || !Arrays.equals(bytes, bytes.length - end.length, bytes.length,
                end, 0, end.length)) { throw error("OCR_IMAGE"); }
        BufferedImage original;
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) { throw error("OCR_IMAGE"); }
            var reader = readers.next();
            try {
                if (!reader.getFormatName().equalsIgnoreCase(format.name())) { throw error("OCR_IMAGE"); }
                reader.setInput(input, true, true);
                var warned = new java.util.concurrent.atomic.AtomicBoolean();
                reader.addIIOReadWarningListener((source, warning) -> warned.set(true));
                pixels(reader.getWidth(0), reader.getHeight(0));
                original = reader.read(0);
                if (original == null) { throw error("OCR_IMAGE"); }
                if (warned.get()) {
                    original.flush();
                    throw error("OCR_IMAGE");
                }
            } finally {
                reader.dispose();
            }
        } catch (DocumentExtractionException failure) {
            throw failure;
        } catch (IOException | RuntimeException invalid) {
            throw error("OCR_IMAGE");
        }
        var raster = new BufferedImage(original.getWidth(), original.getHeight(), BufferedImage.TYPE_BYTE_GRAY);
        var graphics = raster.createGraphics();
        try {
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, raster.getWidth(), raster.getHeight());
            graphics.drawImage(original, 0, 0, null);
        } finally {
            graphics.dispose();
            original.flush();
        }
        try { return checked(recognize(engine, raster), ExtractedDocument.Source.OCR); }
        finally { raster.flush(); }
    }

    static long pixels(double width, double height) throws DocumentExtractionException {
        if (!(width >= 1 && width <= 3500 && height >= 1 && height <= 3500)
                || width * height > 6_000_000) { throw error("OCR_LIMIT"); }
        return (long) width * (long) height;
    }

    static String recognize(OcrEngine engine, BufferedImage raster) throws IOException {
        String recognized = engine.recognize(raster);
        var writer = new PdfTextExtractor.CanonicalWriter();
        writer.write(recognized.replace("\f", "\n"));
        String text = writer.finish().strip();
        if (text.codePoints().noneMatch(Character::isLetterOrDigit)) { throw error("OCR_EMPTY"); }
        return text;
    }

    static ExtractedDocument checked(String text, ExtractedDocument.Source source) throws DocumentExtractionException {
        if (text.length() > PdfTextExtractor.MAX_TEXT_UNITS
                || new TextProcessor().tokenize(text).size() > PdfTextExtractor.MAX_TOKEN_POSITIONS) {
            throw error("OCR_LIMIT");
        }
        return new ExtractedDocument(text, source);
    }

    static DocumentExtractionException error(String reason) {
        return new DocumentExtractionException(DocumentExtractionException.Reason.valueOf(reason));
    }
}
