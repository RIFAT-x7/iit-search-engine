import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;

/** Owns one extraction at a time per server, including startup re-extraction. */
final class OcrService implements DocumentOcr, AutoCloseable {
    @FunctionalInterface
    interface Launch { Process start(ProcessBuilder builder) throws IOException; }

    private final Semaphore slot = new Semaphore(1);
    private final TesseractEngine.Config config;
    private final Launch launch;
    private Process active;
    private boolean closed;

    OcrService(TesseractEngine.Config config) { this(config, ProcessBuilder::start); }

    OcrService(TesseractEngine.Config config, Launch launch) {
        this.config = config;
        this.launch = launch;
    }

    static OcrService configured(Map<String, String> env) throws IOException {
        String exe = env.get("IIT_OCR_EXECUTABLE");
        String models = env.get("IIT_OCR_TESSDATA");
        if (exe == null && models == null) { return null; }
        return new OcrService(TesseractEngine.Config.validate(exe, models));
    }

    public ExtractedDocument extract(DocumentFormat format, byte[] bytes) throws IOException { return run(format.name(), bytes); }
    void probe() throws IOException { run("probe", new byte[0]); }

    private ExtractedDocument run(String operation, byte[] bytes) throws IOException {
        if (bytes.length > OcrWorker.INPUT) { throw OcrWorker.error("OCR_LIMIT"); }
        if (!slot.tryAcquire()) { throw OcrWorker.error("OCR_BUSY"); }
        try {
            Path directory = Files.createTempDirectory("iit-ocr-").toAbsolutePath();
            Path input = directory.resolve("original");
            Process process = null;
            try {
                Files.write(input, bytes);
                var builder = new ProcessBuilder(command(operation, directory))
                        .directory(directory.toFile()).redirectInput(input.toFile());
                var env = builder.environment();
                env.keySet().removeIf(key -> key.startsWith("IIT_") || key.equals("JAVA_TOOL_OPTIONS")
                        || key.equals("JDK_JAVA_OPTIONS") || key.equals("_JAVA_OPTIONS"));
                env.put("TEMP", directory.toString());
                env.put("TMP", directory.toString());
                synchronized (this) {
                    if (closed) { throw OcrWorker.error("OCR_UNAVAILABLE"); }
                    process = launch.start(builder);
                    active = process;
                }
                var result = OcrProcess.read(process, 23, OcrWorker.RESPONSE);
                if (result.exit() != 0) { throw OcrWorker.error("OCR_FAILED"); }
                try (var response = new DataInputStream(new ByteArrayInputStream(result.stdout()))) {
                    String status = response.readUTF();
                    if (!status.equals("OK")) { throw OcrWorker.error(status); }
                    var source = ExtractedDocument.Source.valueOf(response.readUTF());
                    return OcrWorker.checked(TesseractEngine.decode(response.readAllBytes()), source);
                } catch (IllegalArgumentException invalidResponse) {
                    throw OcrWorker.error("OCR_FAILED");
                }
            } finally {
                if (process != null && process.isAlive()) { OcrProcess.stop(process); }
                synchronized (this) { active = null; }
                try { Files.deleteIfExists(directory.resolve("page.png")); }
                finally {
                    try { Files.deleteIfExists(input); }
                    finally { Files.delete(directory); }
                }
            }
        } catch (DocumentExtractionException failure) {
            throw failure;
        } catch (IOException failure) {
            throw OcrWorker.error("OCR_FAILED");
        } finally {
            slot.release();
        }
    }

    private List<String> command(String operation, Path directory) {
        String executable = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toString();
        String classpath = java.util.Arrays.stream(System.getProperty("java.class.path")
                        .split(Pattern.quote(File.pathSeparator)))
                .map(entry -> Path.of(entry).toAbsolutePath().toString())
                .collect(java.util.stream.Collectors.joining(File.pathSeparator));
        return List.of(executable, "-Xmx192m", "-XX:-UsePerfData", "-Djava.awt.headless=true",
                "-Djava.io.tmpdir=" + directory, "-cp", classpath, "OcrWorker", operation,
                config.executable().toString(), config.models().toString());
    }

    @Override
    public synchronized void close() {
        closed = true;
        if (active != null && active.isAlive()) { OcrProcess.stop(active); }
    }

    public static void main(String[] args) throws IOException {
        try (var service = configured(System.getenv())) {
            if (service == null) { throw OcrWorker.error("OCR_UNAVAILABLE"); }
            service.probe();
            System.out.println("Tesseract 5 and English/Bengali language files configured.");
        }
    }
}
