import edu.du.iit.spl1.docworker.protocol.Frame;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

final class LegacyDocTestChild {
    private static final String BANGLA = "\u09ac\u09be\u0982\u09b2\u09be";

    public static void main(String[] args) throws IOException {
        try (var output = new FileOutputStream(FileDescriptor.out)) {
            String text = switch (args[0]) {
                case "path-probe" -> temporaryFileRoundTrip();
                case "snapshot" -> Files.readString(Path.of("input.doc"));
                case "tokens-exact" -> "a ".repeat(50_000);
                case "tokens-excess" -> "a ".repeat(50_001);
                case "units-excess" -> "x".repeat(Frame.MAX_UNITS + 1);
                case "bytes-exact" -> "\u09ac".repeat(Frame.MAX_UNITS);
                default -> throw new IllegalArgumentException("Unknown functional test operation");
            };
            Frame.write(output, Frame.Status.OK, Frame.encode(text));
        }
    }

    private static String temporaryFileRoundTrip() throws IOException {
        System.err.println("path-probe: started");
        Path work = Path.of("").toRealPath();
        Path expected = work.resolve("tmp");
        Path configured = Path.of(System.getProperty("java.io.tmpdir")).toRealPath();
        Path fromEnvironment = Path.of(System.getenv("TEMP")).toRealPath();
        if (!configured.equals(expected) || !fromEnvironment.equals(expected) ||
                !Path.of(System.getenv("TMP")).toRealPath().equals(expected) ||
                !Path.of(System.getenv("TMPDIR")).toRealPath().equals(expected)) {
            throw new IOException("Temporary directory did not resolve inside the job");
        }

        System.err.println("path-probe: configured paths verified");
        Path temporary = Files.createTempFile("probe-", ".txt");
        try {
            if (!temporary.toRealPath().getParent().equals(expected) || !expected.toString().contains(BANGLA)
                    || !Files.isRegularFile(temporary, LinkOption.NOFOLLOW_LINKS)
                    || !Files.getOwner(temporary, LinkOption.NOFOLLOW_LINKS).equals(Files.getOwner(expected))) {
                throw new IOException("Temporary file did not reach the Unicode stage");
            }
            Files.writeString(temporary, BANGLA + " \uD83D\uDE42");
            return Files.readString(temporary);
        } finally {
            Files.delete(temporary);
            System.err.println("path-probe: temporary file removed");
        }
    }
}
