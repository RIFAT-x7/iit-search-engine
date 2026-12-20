import edu.du.iit.spl1.docworker.protocol.Frame;
import edu.du.iit.spl1.docworker.protocol.BijoyRequest;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Trust pins come from deployment configuration outside the worker installation. */
final class DocWorkerBundle {
    private static final int MAX_MANIFEST = 32_768;
    private static final long MAX_BINARY = 20L * 1024 * 1024;
    private static final String MANIFEST = "manifest.tsv";
    private static final Pattern COMPONENT = Pattern.compile("[a-zA-Z0-9][a-zA-Z0-9._-]*");
    private static final String MAIN = "edu.du.iit.spl1.docworker.LegacyDocChild";
    private static final String JAVA_RELEASE = "Temurin-25.0.5.1+2";
    private static final List<String> COORDINATES = List.of(
            "org.apache.poi:poi-scratchpad:6.0.0",
            "org.apache.poi:poi:6.0.0",
            "org.apache.commons:commons-collections4:4.6.0",
            "com.zaxxer:SparseBitSet:1.3",
            "org.apache.logging.log4j:log4j-api:2.26.1",
            "org.apache.commons:commons-math3:3.6.1",
            "commons-codec:commons-codec:1.23.0",
            "commons-io:commons-io:2.22.0");

    private final Path root;
    private final Path java;
    private final Pin javaPin;
    private final String manifestDigest;
    private final DocWorkerSupervisor.Child child;
    private final boolean bijoy;

    private record Pin(long size, String sha256) {}
    private record Entry(String path, String coordinate, Pin pin) {}

    @FunctionalInterface
    interface VerificationCheckpoint {
        void check() throws IOException;
    }

    DocWorkerBundle(Path root, Path java, long javaSize, String javaSha256, String manifestDigest) throws IOException {
        this.root = canonicalDirectory(root);
        this.java = canonicalFile(java);
        this.javaPin = new Pin(javaSize, javaSha256);
        this.manifestDigest = manifestDigest;
        require(java.getFileName().toString().equalsIgnoreCase("java.exe") && Files.isExecutable(java));
        Verified verified = verifyBundle(() -> {});
        this.bijoy = verified.bijoy();
        this.child = new DocWorkerSupervisor.Child(String.join(File.pathSeparator, verified.classpath()), MAIN, List.of());
    }

    Path java() { return java; }
    DocWorkerSupervisor.Child child() { return child; }
    boolean supportsBijoy() { return bijoy; }
    DocWorkerSupervisor.Child child(BijoyRequest request) {
        return new DocWorkerSupervisor.Child(child.classpath(), MAIN, request.arguments());
    }

    List<String> verify() throws IOException {
        return verifyBundle(() -> {}).classpath();
    }

    void verify(VerificationCheckpoint checkpoint) throws IOException {
        verifyBundle(checkpoint);
    }

    private record Verified(List<String> classpath, boolean bijoy) {}

    private Verified verifyBundle(VerificationCheckpoint checkpoint) throws IOException {
        checkpoint.check();
        require(canonicalDirectory(root).equals(root));
        checkFile(java, javaPin, checkpoint);
        checkpoint.check();
        Path manifest = canonicalFile(root.resolve(MANIFEST));
        byte[] data;
        try (var input = Files.newInputStream(manifest, LinkOption.NOFOLLOW_LINKS)) {
            data = input.readNBytes(MAX_MANIFEST + 1);
        }
        require(data.length <= MAX_MANIFEST && hex(digest().digest(data)).equals(manifestDigest));
        String[] lines = new String(data, StandardCharsets.US_ASCII).split("\n", -1);
        require(lines.length > COORDINATES.size() + 5);
        boolean hasBijoy = lines[1].equals("protocol\t" + Frame.VERSION + "+" + BijoyRequest.CONVERTER_VERSION);
        require(lines[0].equals("doc-worker-bundle\t1")
                && (hasBijoy || lines[1].equals("protocol\t" + Frame.VERSION)) && lines[2].equals("main\t" + MAIN)
                && lines[3].equals("java\t" + JAVA_RELEASE) && lines[lines.length - 1].isEmpty());

        Map<String, Set<String>> directories = Map.of(
                "", new java.util.HashSet<>(Set.of(MANIFEST, "lib", "licenses", "notices")),
                "lib", new java.util.HashSet<>(), "licenses", new java.util.HashSet<>(),
                "notices", new java.util.HashSet<>());
        List<String> classpath = new ArrayList<>();
        for (int i = 4; i < lines.length - 1; i++) {
            Entry entry = row(lines[i]);
            int slash = entry.path().indexOf('/');
            String folder = slash < 0 ? "" : entry.path().substring(0, slash);
            String filename = entry.path().substring(slash + 1);
            require(directories.containsKey(folder) && COMPONENT.matcher(filename).matches()
                    && !filename.endsWith(".") && directories.get(folder).add(filename));
            Path path = root.resolve(entry.path());
            if (i == 4) {
                require(entry.path().equals("doc-worker.jar") && entry.coordinate().equals("local:doc-worker:1"));
                classpath.add(path.toString());
            } else if (i < 5 + COORDINATES.size()) {
                String coordinate = COORDINATES.get(i - 5);
                String[] parts = coordinate.split(":");
                require(entry.coordinate().equals(coordinate)
                        && entry.path().equals("lib/" + parts[1] + "-" + parts[2] + ".jar"));
                classpath.add(path.toString());
            } else {
                require(folder.equals("licenses") || folder.equals("notices"));
            }
            checkFile(path, entry.pin(), checkpoint);
        }
        require(!directories.get("licenses").isEmpty() && !directories.get("notices").isEmpty());
        require(!hasBijoy || directories.get("notices").contains("BIJOY_DIGITS_ATTRIBUTION.md"));
        for (var entry : directories.entrySet()) {
            checkpoint.check();
            Path dir = canonicalDirectory(root.resolve(entry.getKey()));
            try (var children = Files.list(dir)) {
                List<String> names = children.limit(entry.getValue().size() + 1L)
                        .map(path -> path.getFileName().toString()).toList();
                require(names.size() == entry.getValue().size() && entry.getValue().containsAll(names));
            }
        }
        checkpoint.check();
        return new Verified(classpath, hasBijoy);
    }

    private static Entry row(String line) throws IOException {
        String[] columns = line.split("\t", -1);
        require(columns.length == 4 && columns[2].matches("[1-9][0-9]{0,8}") && columns[3].matches("[0-9a-f]{64}"));
        return new Entry(columns[0], columns[1], new Pin(Long.parseLong(columns[2]), columns[3]));
    }

    private static void checkFile(Path path, Pin pin, VerificationCheckpoint checkpoint) throws IOException {
        checkpoint.check();
        require(pin.size > 0 && pin.size <= MAX_BINARY && Files.size(canonicalFile(path)) == pin.size);
        var hash = digest();
        try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] chunk = new byte[16_384];
            long left = pin.size;
            while (left > 0) {
                checkpoint.check();
                int got = input.read(chunk, 0, (int) Math.min(chunk.length, left));
                require(got > 0);
                hash.update(chunk, 0, got);
                left -= got;
            }
            require(input.read() < 0);
        }
        require(hex(hash.digest()).equals(pin.sha256));
    }

    static Path canonicalDirectory(Path path) throws IOException {
        require(path != null && path.isAbsolute() && path.normalize().equals(path)
                && path.toString().indexOf(File.pathSeparatorChar) < 0
                && path.toString().indexOf('*') < 0);
        var attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        require(attributes.isDirectory() && !attributes.isSymbolicLink() && !attributes.isOther()
                && path.equals(path.toRealPath()));
        return path;
    }

    private static Path canonicalFile(Path path) throws IOException {
        require(path != null && path.getParent() != null);
        canonicalDirectory(path.getParent());
        var attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        require(attributes.isRegularFile() && !attributes.isSymbolicLink() && !attributes.isOther()
                && path.equals(path.toRealPath()));
        return path;
    }

    static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    private static String hex(byte[] hash) { return HexFormat.of().formatHex(hash); }

    private static void require(boolean valid) throws IOException {
        if (!valid) {
            throw new IOException("Invalid DOC worker installation");
        }
    }
}
