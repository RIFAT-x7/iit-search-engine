import edu.du.iit.spl1.docworker.protocol.Frame;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.HexFormat;
import java.util.List;

final class LegacyDocAdapterTests {
    private static final Set<String> CHECKS = new HashSet<>();
    private static final String BANGLA = "\u09ac\u09be\u0982\u09b2\u09be";
    private final Path original;
    private final Path java;
    private final long javaBytes;
    private final String javaHash;
    private final String manifestHash;
    private final Path root;
    private final Path results;
    private final Path controls;


    private record Fixture(String name, Path file, String digest, String text, int positions) {
        byte[] verifiedBytes() throws IOException {
            byte[] original = Files.readAllBytes(file);
            String actual = HexFormat.of().formatHex(DocWorkerBundle.digest().digest(original));
            if (!actual.equals(digest)) {
                throw new IOException("Fixture changed " + name);
            }
            return original;
        }
    }

    private LegacyDocAdapterTests(String[] args) throws IOException {
        original = Path.of(args[0]);
        java = Path.of(args[1]);
        javaBytes = Long.parseLong(args[2]);
        javaHash = args[3];
        manifestHash = args[4];
        root = Files.createDirectory(Path.of(args[5]));
        results = Path.of(args[6]);
        controls = Path.of(args[7]);
    }

    public static void main(String[] args) throws Exception {
        new LegacyDocAdapterTests(args).run();
    }

    private void run() throws Exception {
        List<Fixture> fixtures = fixtures();
        Fixture ordinary = fixtures.stream().filter(f -> f.name.equals("ordinary-word.doc")).findFirst().orElseThrow();
        Path stage = Files.createDirectory(root.resolve("stage"));
        Path spaceStage = Files.createDirectory(root.resolve("staging with spaces"));
        Path unicodeStage = Files.createDirectory(root.resolve("staging " + BANGLA));
        Path offline = copy(original, root.resolve("offline-copy"));
        Path spaceInstall = copy(original, root.resolve("install with spaces"));
        Path unicodeInstall = copy(original, root.resolve("space and " + BANGLA));
        configuration("original-install", original, stage, ordinary);
        configuration("offline-copy", offline, stage, ordinary);
        configuration("spaces-in-install-and-stage", spaceInstall, spaceStage, ordinary);
        configuration("unicode-install-only", unicodeInstall, stage, ordinary);
        configuration("unicode-stage-only", offline, unicodeStage, ordinary);
        genuine(unicodeInstall, unicodeStage, fixtures);
        paths(unicodeStage);
        boundaries(stage);
        originalByteOwnership(stage);
    }

    private List<Fixture> fixtures() throws IOException {
        List<Fixture> items = new ArrayList<>();
        for (String line : Files.readAllLines(results.resolve("genuine-fixtures.tsv"), StandardCharsets.UTF_8)) {
            String[] fields = line.split("\t", -1);
            items.add(new Fixture(fields[0], Path.of(fields[1]), fields[2],
                    new String(HexFormat.of().parseHex(fields[3]), StandardCharsets.UTF_8),
                    Integer.parseInt(fields[4])));
        }
        if (items.size() != 8) {
            throw new IOException("Expected eight fixtures");
        }
        return items;
    }

    private void configuration(String name, Path install, Path stage, Fixture ordinary) throws Exception {
        try (var adapter = new LegacyDocAdapter(install, stage, java, javaBytes, javaHash, manifestHash)) {
            String text = adapter.extract(ordinary.verifiedBytes());
            Path workingDirectory = Path.of("").toRealPath();
            check(name, text.equals(ordinary.text) && empty(stage)
                            && !workingDirectory.startsWith(install) && !workingDirectory.startsWith(stage),
                    "exact ordinary DOC and an empty stage from unrelated cwd",
                    "install=" + install + " stage=" + stage + " cwd=" + workingDirectory);
        }
    }

    private void genuine(Path install, Path stage, List<Fixture> fixtures) throws Exception {
        DocWorkerBundle verified = bundle(install);
        List<Process> owned = new ArrayList<>();
        List<String> rows = new ArrayList<>(List.of("fixture\tsha256\tpositions\tutf16\tutf8\tfirst_pid\tsecond_pid\tcanonical_utf8_hex"));
        var hooks = new DocWorkerSupervisor.Hooks() {
            @Override public Process start(ProcessBuilder builder) throws IOException {
                Process child = builder.start();
                owned.add(child);
                return child;
            }
        };
        try (var adapter = new LegacyDocAdapter(verified, new DocWorkerSupervisor(java, stage, hooks))) {
            for (Fixture fixture : fixtures) {
                int before = owned.size();
                String first = adapter.extract(fixture.verifiedBytes());
                boolean firstClean = empty(stage);
                String second = adapter.extract(fixture.verifiedBytes());
                boolean secondClean = empty(stage);
                int firstPositions = new TextProcessor().tokenize(first).size();
                int secondPositions = new TextProcessor().tokenize(second).size();
                boolean exits = owned.size() == before + 2 &&
                        owned.subList(before, before + 2).stream().noneMatch(Process::isAlive)
                        && owned.get(before).exitValue() == 0 && owned.get(before + 1).exitValue() == 0;
                check("genuine-" + fixture.name, first.equals(fixture.text) && second.equals(fixture.text)
                                && firstPositions == fixture.positions && secondPositions == fixture.positions
                                && exits && firstClean && secondClean,
                        "two exact outputs, " + fixture.positions + " positions, zero exits, clean stage",
                        firstPositions + "/" + secondPositions + " positions; exit and cleanup verified");
                rows.add(String.join("\t", fixture.name, fixture.digest, Integer.toString(firstPositions),
                        Integer.toString(first.length()), Integer.toString(Frame.encode(first).length),
                        Long.toString(owned.get(before).pid()), Long.toString(owned.get(before + 1).pid()),
                        hex(first)));
            }
        }
        Files.write(results.resolve("fixture-observations.tsv"), rows, StandardCharsets.UTF_8);
    }

    private void paths(Path unicodeStage) throws Exception {
        Path unicodeControls = copy(controls, root.resolve("probe classes " + BANGLA));
        var child = new DocWorkerSupervisor.Child(unicodeControls.toString(), "LegacyDocTestChild", List.of("path-probe"));
        try (var worker = new DocWorkerSupervisor(java, unicodeStage)) {
            var e = worker.invoke(new byte[]{'X'}, child, Duration.ofSeconds(5), null);
            String text = e.result().text();
            String hex = text == null ? e.result().status() + " " + e.diagnostics().replaceAll("\\R", " ")
                    : hex(text);
            check("unicode-classpath-and-real-private-temp-file",
                    text != null && text.equals(BANGLA + " \uD83D\uDE42") && e.exited() && e.cleaned()
                            && empty(unicodeStage),
                    "probe class loaded and file created in real Unicode tmp; e0a6ace0a6bee0a682e0a6b2e0a6be20f09f9982",
                    hex);
        }
    }

    private void boundaries(Path staging) throws Exception {
        try (var actual = new LegacyDocAdapter(original, staging, java, javaBytes, javaHash, manifestHash)) {
            failure("adapter-null", actual, null, DocumentExtractionException.Reason.INVALID_DOC);
            failure("adapter-empty", actual, new byte[0], DocumentExtractionException.Reason.INVALID_DOC);
            failure("adapter-input-over-limit", actual, new byte[Frame.MAX_INPUT + 1],
                    DocumentExtractionException.Reason.DOC_INPUT_LIMIT);
            failure("adapter-unsupported-plain-text", actual, "Plain text example.".getBytes(StandardCharsets.UTF_8),
                    DocumentExtractionException.Reason.INVALID_DOC);
        }
        byte[] input = {'X'};
        try (var adapter = controlled("tokens-exact", staging)) {
            String text = adapter.extract(input);
            int positions = new TextProcessor().tokenize(text).size();
            check("accept-exactly-50000-positions-including-stop-words",
                    positions == 50_000 && text.equals("a ".repeat(50_000)), "50000", Integer.toString(positions));
        }
        try (var adapter = controlled("tokens-excess", staging)) {
            failure("reject-50001-positions-in-actual-acceptance-path", adapter, input,
                    DocumentExtractionException.Reason.DOC_TOKEN_LIMIT);
        }
        try (var adapter = controlled("units-excess", staging)) {
            failure("reject-200001-utf16-units-below-byte-cap", adapter, input,
                    DocumentExtractionException.Reason.DOC_TEXT_LIMIT);
        }
        try (var adapter = controlled("bytes-exact", staging)) {
            String text = adapter.extract(input);
            check("accept-exact-utf8-and-utf16-caps", text.length() == 200_000
                            && Frame.encode(text).length == 600_000 && text.equals("\u09AC".repeat(200_000)),
                    "200000 UTF-16 / 600000 UTF-8", text.length() + " UTF-16 / " + Frame.encode(text).length + " UTF-8");
        }
        check("functional-stage-empty-after-boundaries", empty(staging), "empty", "empty");
    }

    private void originalByteOwnership(Path stage) throws Exception {
        byte[] callerBytes = "Owned original bytes".getBytes(StandardCharsets.UTF_8);
        DocWorkerBundle approved = bundle(original);
        var hooks = new DocWorkerSupervisor.Hooks() {
            @Override public void at(String point) {
                if (point.equals("created-job")) {
                    Arrays.fill(callerBytes, (byte) '!');
                }
            }
            @Override public Process start(ProcessBuilder builder) throws IOException {
                return startControl(builder, "snapshot");
            }
        };
        try (var adapter = new LegacyDocAdapter(approved, new DocWorkerSupervisor(java, stage, hooks))) {
            String text = adapter.extract(callerBytes);
            check("stage-snapshot-is-independent-of-caller-mutation",
                    text.equals("Owned original bytes") && callerBytes[0] == '!' && empty(stage),
                    "original text observed and stage empty after caller mutation", text);
        }
    }

    private DocWorkerBundle bundle(Path install) throws IOException {
        return new DocWorkerBundle(install, java, javaBytes, javaHash, manifestHash);
    }

    private LegacyDocAdapter controlled(String mode, Path staging) throws IOException {
        DocWorkerBundle approved = bundle(original);
        var hooks = new DocWorkerSupervisor.Hooks() {
            @Override public Process start(ProcessBuilder builder) throws IOException {
                return startControl(builder, mode);
            }
        };
        return new LegacyDocAdapter(approved, new DocWorkerSupervisor(java, staging, hooks));
    }

    private Process startControl(ProcessBuilder builder, String mode) throws IOException {
        var command = builder.command();
        command.set(command.size() - 2, controls.toString());
        command.set(command.size() - 1, "LegacyDocTestChild");
        command.add(mode);
        return builder.start();
    }

    private static void check(String name, boolean passed, String expected, String observed) {
        if (!CHECKS.add(name)) {
            throw new AssertionError("Duplicate case: " + name);
        }
        System.out.printf("%s\t%s\t%s\t%s%n", passed ? "PASS" : "FAIL", name, expected, observed);
        if (!passed) {
            throw new AssertionError(name);
        }
    }

    private static boolean empty(Path directory) throws IOException {
        try (var entries = Files.list(directory)) {
            return entries.findAny().isEmpty();
        }
    }

    private static String hex(String text) throws IOException {
        return HexFormat.of().formatHex(Frame.encode(text));
    }

    private static void failure(String name, LegacyDocAdapter adapter, byte[] bytes,
                                DocumentExtractionException.Reason expected) throws Exception {
        String observed = "accepted";
        try {
            adapter.extract(bytes);
        } catch (DocumentExtractionException e) {
            observed = e.reason().name();
            if (e.getCause() != null || e.getMessage().contains("\\\\") || e.getMessage().contains("LegacyDocTestChild")) {
                throw new AssertionError("Parser diagnostics escaped to app");
            }
        }
        check(name, observed.equals(expected.name()), expected.name(), observed);
    }

    private static Path copy(Path source, Path target) throws IOException {
        try (var walk = Files.walk(source)) {
            for (Path p : walk.sorted().toList()) {
                Path t = target.resolve(source.relativize(p));
                if (Files.isDirectory(p)) {
                    Files.createDirectory(t);
                } else {
                    Files.copy(p, t);
                }
            }
        }
        return target;
    }
}
