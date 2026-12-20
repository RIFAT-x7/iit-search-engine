import edu.du.iit.spl1.docworker.protocol.Frame;
import edu.du.iit.spl1.docworker.protocol.BijoyRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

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
    private final boolean skipUnicodeProbe;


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
        skipUnicodeProbe = args.length == 9 && "--skip-unicode-path-probe".equals(args[8]);
    }

    public static void main(String[] args) throws Exception {
        new LegacyDocAdapterTests(args).run();
    }

    private void run() throws Exception {
        List<Fixture> fixtures = fixtures();
        Fixture ordinary = fixtures.stream().filter(f -> f.name.equals("ordinary-word.doc")).findFirst().orElseThrow();
        List<String> ordinaryTokens = List.of("iit", "academic", "notice", "the", "algorithms", "class",
                "will", "begin", "at", "ten", "\u09ac\u09be\u0982\u09b2\u09be",
                "\u098f\u0995\u09be\u09a1\u09c7\u09ae\u09bf\u0995", "\u09a8\u09cb\u099f\u09bf\u09b6");
        if (!new TextProcessor().tokenize(ordinary.text).equals(ordinaryTokens)
                || ordinary.positions != ordinaryTokens.size()) {
            throw new AssertionError("Ordinary fixture tokens disagree with the specified Unicode sequence");
        }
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
        bijoyProtocol(stage, ordinary, fixtures.get(1));
        boundaries(stage);
        originalByteOwnership(stage);
        deadlineAndCancellation(stage);
        closeDuringStaging(stage);
        rejectUnsafeTemporaryEntry();
        if (skipUnicodeProbe) { System.out.println("SKIP\tunicode-classpath-and-real-private-temp-file"); }
        else { paths(unicodeStage); }
    }

    private void bijoyProtocol(Path stage, Fixture ordinary, Fixture other) throws Exception {
        byte[] input = ordinary.verifiedBytes();
        byte[] snapshot = input.clone();
        var verified = bundle(original);
        check("bijoy-bundle-capability", verified.supportsBijoy() && verified.verify().size() == 9,
                "pinned worker and eight dependencies", "verified classpath");
        try (var supervisor = new DocWorkerSupervisor(java, stage);
             var adapter = new LegacyDocAdapter(verified, supervisor)) {
            var discovery = adapter.discoverBijoy(input);
            var otherDiscovery = adapter.discoverBijoy(other.verifiedBytes());
            check("bijoy-binary-discovery", discovery.groups().isEmpty()
                            && !discovery.binding().equals(otherDiscovery.binding()) && Arrays.equals(input, snapshot),
                    "no eligible groups, distinct document bindings and preserved bytes", discovery.toString());
            var group = new BijoyRequest.Group(0, 1);
            for (var checkCase : List.of(
                    new BijoyRequest.Selection(discovery.binding(), List.of(group)),
                    new BijoyRequest.Selection(otherDiscovery.binding(), List.of(group)))) {
                try {
                    adapter.extractBijoy(input, checkCase);
                    throw new AssertionError("Expected rejected selection");
                } catch (DocumentExtractionException error) {
                    if (error.reason() != DocumentExtractionException.Reason.DOC_INVALID_CONVERSION_SELECTION) { throw error; }
                }
            }
            check("bijoy-ineligible-and-stale-selection", empty(stage),
                    "both rejected with specific adapter reason and clean stage", "rejected and cleaned");
            for (var args : List.of(List.of("discover", "bijoy-52"), List.of("anything", "bijoy-2000"),
                    List.of("convert", "bijoy-2000", discovery.binding(), "0:1", "0:1"),
                    Collections.nCopies(BijoyRequest.MAX_GROUPS + 4, "x"))) {
                var base = verified.child();
                var result = supervisor.invoke(input, new DocWorkerSupervisor.Child(base.classpath(), base.mainClass(), args),
                        DocWorkerSupervisor.DEADLINE, verified);
                if (result.result().status() != Frame.Status.INVALID_OPTIONS || !result.exited() || !result.cleaned()) {
                    throw new AssertionError("Invalid options were not rejected and cleaned: " + result);
                }
            }
            check("bijoy-invalid-wire-options", empty(stage), "four invalid requests rejected and cleaned", "rejected");
        }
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
            var e = worker.invoke(new byte[]{'X'}, child, DocWorkerSupervisor.DEADLINE, null);
            String text = e.result().text();
            String output = text == null ? e.result().status().name() : hex(text);
            check("unicode-classpath-and-real-private-temp-file",
                    text != null && text.equals(BANGLA + " \uD83D\uDE42") && e.exited()
                            && Integer.valueOf(0).equals(e.exitCode()) && e.cleaned()
                            && empty(unicodeStage),
                    "probe class loaded and file created in real Unicode tmp; e0a6ace0a6bee0a682e0a6b2e0a6be20f09f9982",
                    output + "; native exit=" + e.exitCode() + "; cleaned=" + e.cleaned()
                            + "; child diagnostics=" + e.diagnostics().replaceAll("\\R", " "));
        }
    }

    private void deadlineAndCancellation(Path stage) throws Exception {
        DocWorkerBundle verified = bundle(original);
        byte[] input = {'X'};
        Duration budget = Duration.ofSeconds(1);
        for (String stopAt : List.of("before-verification", "before-staging", "created-job", "stage-write", "before-start")) {
            var hooks = new DocWorkerSupervisor.Hooks() {
                private long now;

                @Override public long nanoTime() { return now; }

                @Override public void at(String point) {
                    if (point.equals(stopAt)) { now = budget.toNanos(); }
                }

                @Override public Process start(ProcessBuilder builder) {
                    throw new AssertionError("Expired request attempted launch: " + stopAt);
                }
            };
            try (var worker = new DocWorkerSupervisor(java, stage, hooks)) {
                var e = worker.invoke(input, verified.child(), budget, verified);
                check("deadline-" + stopAt, e.result().status() == Frame.Status.TIMEOUT && !e.started()
                                && e.exitCode() == null && e.cleaned() && empty(stage) && input[0] == 'X',
                        "timeout, no launch, original bytes intact and stage empty", e.result().status().name());
            }
        }

        var interruptedStage = new DocWorkerSupervisor.Hooks() {
            @Override public void at(String point) {
                if (point.equals("stage-write")) { Thread.currentThread().interrupt(); }
            }

            @Override public Process start(ProcessBuilder builder) {
                throw new AssertionError("Interrupted staging attempted launch");
            }
        };
        try (var worker = new DocWorkerSupervisor(java, stage, interruptedStage)) {
            var e = worker.invoke(input, verified.child(), DocWorkerSupervisor.DEADLINE, verified);
            check("interrupted-stage", Thread.interrupted() && e.result().status() == Frame.Status.CHILD_PROCESS_FAILURE
                            && !e.started() && e.cleaned() && empty(stage) && input[0] == 'X',
                    "interrupt restored after cleanup, no launch", e.result().status().name());
        }

        var lateResult = new DocWorkerSupervisor.Hooks() {
            private long offset;

            @Override public long nanoTime() { return System.nanoTime() + offset; }

            @Override public void at(String point) {
                if (point.equals("cleanup-confirmation")) { offset = DocWorkerSupervisor.DEADLINE.toNanos(); }
            }
        };
        var child = new DocWorkerSupervisor.Child(controls.toString(), "LegacyDocTestChild", List.of("snapshot"));
        try (var worker = new DocWorkerSupervisor(java, stage, lateResult)) {
            var e = worker.invoke(input, child, DocWorkerSupervisor.DEADLINE, null);
            check("deadline-before-result-delivery", e.result().status() == Frame.Status.TIMEOUT && e.started()
                            && e.exited() && Integer.valueOf(0).equals(e.exitCode()) && e.cleaned() && empty(stage),
                    "native exit 0, stage empty and expired result withheld",
                    e.result().status() + "; native exit=" + e.exitCode());
        }
    }

    private void closeDuringStaging(Path stage) throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var hooks = new DocWorkerSupervisor.Hooks() {
            @Override public void at(String point) throws IOException, InterruptedException {
                if (point.equals("stage-write")) {
                    entered.countDown();
                    if (!release.await(10, TimeUnit.SECONDS)) { throw new IOException("Staging test gate expired"); }
                }
            }

            @Override public Process start(ProcessBuilder builder) {
                throw new AssertionError("Closed supervisor attempted launch");
            }
        };
        var worker = new DocWorkerSupervisor(java, stage, hooks);
        var child = new DocWorkerSupervisor.Child(controls.toString(), "LegacyDocTestChild", List.of("snapshot"));
        var request = new FutureTask<>(() -> worker.invoke(new byte[]{'X'}, child, DocWorkerSupervisor.DEADLINE, null));
        Thread.ofPlatform().daemon().start(request);
        boolean closedWhileActive = false;
        boolean stillStaged;
        try {
            if (!entered.await(5, TimeUnit.SECONDS)) { throw new AssertionError("Request did not reach staging"); }
            try { worker.close(); }
            catch (IOException expected) { closedWhileActive = true; }
            stillStaged = !empty(stage) && !request.isDone();
        } finally {
            release.countDown();
        }
        var e = request.get(10, TimeUnit.SECONDS);
        worker.close();
        check("close-during-staging", closedWhileActive && stillStaged && !e.started() && e.cleaned()
                        && e.result().status() == Frame.Status.CHILD_PROCESS_FAILURE && empty(stage),
                "bounded close reports active staging, sole invocation owner then removes artifacts", e.result().status().name());
    }

    private void rejectUnsafeTemporaryEntry() throws Exception {
        Path stage = Files.createDirectory(root.resolve("private-entry-rejection"));
        byte[] sentinel = {7};
        Path[] unexpected = new Path[1];
        var hooks = new DocWorkerSupervisor.Hooks() {
            @Override public void at(String point) throws IOException {
                if (point.equals("created-job")) {
                    try (var entries = Files.list(stage)) {
                        unexpected[0] = entries.findFirst().orElseThrow().resolve("tmp");
                    }
                    Files.write(unexpected[0], sentinel, StandardOpenOption.CREATE_NEW);
                }
            }

            @Override public Process start(ProcessBuilder builder) {
                throw new AssertionError("Unexpected temporary entry permitted launch");
            }
        };
        var worker = new DocWorkerSupervisor(java, stage, hooks);
        var e = worker.invoke(new byte[]{'X'}, bundle(original).child(), DocWorkerSupervisor.DEADLINE, null);
        boolean shutdownRefused = false;
        try { worker.close(); }
        catch (IOException expected) { shutdownRefused = true; }
        check("unexpected-temp-entry-preserved", e.result().status() == Frame.Status.CLEANUP_FAILURE
                        && !e.started() && !e.cleaned() && shutdownRefused
                        && Arrays.equals(sentinel, Files.readAllBytes(unexpected[0])),
                "no launch or removal of an unowned entry; shutdown reports incomplete cleanup", e.result().status().name());
        Files.delete(unexpected[0]);
        Files.delete(unexpected[0].getParent());
        Files.delete(stage);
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
