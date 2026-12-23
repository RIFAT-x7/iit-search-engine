import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import javax.imageio.ImageIO;

final class TesseractEngine implements OcrEngine {
    record Config(Path executable, Path models) {
        static Config validate(String command, String data) throws IOException {
            if (command == null || command.isBlank()) { throw OcrWorker.error("OCR_UNAVAILABLE"); }
            Path exe = Path.of(command);
            if (!exe.isAbsolute() || !Files.isRegularFile(exe, LinkOption.NOFOLLOW_LINKS)
                    || !Files.isExecutable(exe)
                    || (System.getProperty("os.name").startsWith("Windows")
                        && !exe.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".exe"))) {
                throw OcrWorker.error("OCR_UNAVAILABLE");
            }
            if (data == null || data.isBlank()) { throw OcrWorker.error("OCR_MODELS"); }
            Path models = Path.of(data);
            if (!models.isAbsolute() || !Files.isDirectory(models, LinkOption.NOFOLLOW_LINKS)) {
                throw OcrWorker.error("OCR_MODELS");
            }
            for (String lang : List.of("eng", "ben")) {
                Path model = models.resolve(lang + ".traineddata");
                if (!Files.isRegularFile(model, LinkOption.NOFOLLOW_LINKS) || !Files.isReadable(model)
                        || Files.size(model) == 0 || Files.size(model) > 32L * 1024 * 1024) {
                    throw OcrWorker.error("OCR_MODELS");
                }
            }
            return new Config(exe.toRealPath(), models.toRealPath());
        }

        void probe(Path directory) throws IOException {
            var version = run(directory, 3, 4096, executable.toString(), "--version");
            if (version.exit() != 0 || !isSupportedVersion(decode(version.stdout()))) {
                throw OcrWorker.error("OCR_UNAVAILABLE");
            }
        }
    }

    static boolean isSupportedVersion(String version) {
        return version.startsWith("tesseract 5.") || version.startsWith("tesseract v5.");
    }

    private final Config config;
    private final Path directory;

    TesseractEngine(Config config, Path directory) {
        this.config = config;
        this.directory = directory;
    }

    @Override
    public String recognize(BufferedImage image) throws IOException {
        Path raster = directory.resolve("page.png");
        try {
            if (!ImageIO.write(image, "png", raster.toFile())) { throw OcrWorker.error("OCR_FAILED"); }
            var result = run(directory, 5, 100_000, config.executable().toString(), raster.toString(), "stdout",
                    "--tessdata-dir", config.models().toString(), "-l", "eng+ben", "--oem", "1",
                    "--psm", "3", "--dpi", Integer.toString(OcrWorker.DPI));
            String diagnostic = new String(result.stderr(), StandardCharsets.UTF_8);
            if (diagnostic.contains("Failed loading language") || diagnostic.contains("Error opening data file")) {
                throw OcrWorker.error("OCR_MODELS");
            }
            if (result.exit() != 0) { throw OcrWorker.error("OCR_FAILED"); }
            return decode(result.stdout());
        } finally {
            Files.deleteIfExists(raster);
        }
    }

    private static OcrProcess.Result run(Path directory, int seconds, int max, String... args) throws IOException {
        var builder = new ProcessBuilder(args).directory(directory.toFile());
        builder.environment().remove("TESSDATA_PREFIX");
        builder.environment().put("OMP_THREAD_LIMIT", "1");
        Process process;
        try { process = builder.start(); }
        catch (IOException unavailable) { throw OcrWorker.error("OCR_UNAVAILABLE"); }
        try {
            process.getOutputStream().close();
            return OcrProcess.read(process, seconds, max);
        } finally {
            if (process.isAlive()) { OcrProcess.stop(process); }
        }
    }

    static String decode(byte[] bytes) throws IOException {
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    }
}
