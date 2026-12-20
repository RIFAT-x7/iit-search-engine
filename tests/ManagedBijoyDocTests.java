import edu.du.iit.spl1.docworker.protocol.BijoyRequest;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** Managed-store integration with a supervised synthetic renderer fixture, using the pinned worker classes. */
final class ManagedBijoyDocTests {
    private static final String NAME = "legacy.doc";
    private static final String MIDDLE = "English বাংলা";
    private static final byte[] ORIGINAL = fixture("Avwg eB cwo|", "Kjg");
    private static final byte[] NEXT = fixture("Kjg", "Avwg");
    private static final byte[] UNSUPPORTED = fixture("\u00b6", "Avwg");
    private static final String EXPECTED = "আমি বই পড়ি।\n" + MIDDLE + "\nকলম";
    private static final String NEXT_EXPECTED = "কলম\n" + MIDDLE + "\nআমি";
    private static final String DEFAULT_NEXT = "Kjg\n" + MIDDLE + "\nAvwg";

    public static void main(String[] args) throws Exception {
        Path base = Files.createTempDirectory("doc-");
        try (AutoCloseable cleanup = () -> deleteCollection(base)) {
            var bundle = new DocWorkerBundle(Path.of(args[0]), Path.of(args[1]), Long.parseLong(args[2]),
                    args[3], args[4]);
            var launch = new SyntheticLaunch(Path.of(args[5]).toAbsolutePath());
            Path stage = Files.createDirectory(base.resolve("stage"));
            try (var worker = worker(bundle, stage, launch)) {
                var selected = worker.discoverBijoy(ORIGINAL);
                var next = worker.discoverBijoy(NEXT);
                var unsupported = worker.discoverBijoy(UNSUPPORTED);
                check(selected.groups().size() == 2 && !selected.binding().equals(next.binding()), "fixture discovery");
                persistence(base.resolve("persistence"), worker, selected, next);
                legacyCompatibility(base.resolve("mixed"), worker, selected);
                invalidMetadata(base.resolve("invalid-metadata"), worker, selected);
                failures(base.resolve("failures"), worker, selected, next, unsupported, launch);
                rollback(base.resolve("rollback"), worker, selected, next);
                recover(base, worker, selected, next, launch);
            }
            try (var closed = worker(bundle, stage, launch)) {
                closed.close();
                rejectExtraction(DocumentExtractionException.Reason.DOC_PARSER_FAILURE,
                        () -> open(base.resolve("failures"), closed));
                check(Arrays.equals(ORIGINAL, Files.readAllBytes(base.resolve("failures").resolve(NAME))),
                        "closed-worker reopen changed the original");
            }
            try (var entries = Files.list(stage)) { check(entries.findAny().isEmpty(), "staged files remain"); }
        }
    }

    private static void deleteCollection(Path base) throws IOException {
        List<Path> cleanup;
        try (var paths = Files.walk(base)) {
            cleanup = paths.sorted(Comparator.reverseOrder()).toList();
        }
        for (Path path : cleanup) { Files.delete(path); }
    }

    private static void legacyCompatibility(Path root, LegacyDocAdapter worker, BijoyRequest.Selection selected)
            throws Exception {
        String docxName = "legacy.docx";
        byte[] docx = DocxTextExtractorTests.bijoyManagedFixture("Kjg");
        var docxSelection = new DocxBijoySelection.Selection(DocxBijoySelection.discover(docx).binding(),
                DocxBijoySelection.CONVERTER_VERSION, List.of(0));
        try (var store = DocumentStore.openMixed(root)) { store.addBijoyDocx(docxName, docx, docxSelection); }
        var originalEncoding = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(originalEncoding)) {
            out.writeInt(0x49425431);
            out.writeShort(1);
            out.writeUTF(docxName);
            out.writeUTF("explicit-groups");
            out.writeUTF("bijoy-2000");
            out.writeUTF(docxSelection.converterVersion());
            out.writeUTF(docxSelection.binding());
            out.writeShort(1);
            out.writeShort(0);
            out.writeBoolean(false);
        }
        check(Arrays.equals(originalEncoding.toByteArray(), Files.readAllBytes(settings(root))), "IBT1 DOCX bytes changed");
        Files.write(settings(root), originalEncoding.toByteArray());
        try (var store = open(root, worker)) { store.addBijoyDoc(NAME, ORIGINAL, selected); }
        try (var store = open(root, worker)) {
            verify(root, store, ORIGINAL, EXPECTED);
            var content = store.getSearchEngine().findIndexedContent(docxName);
            check(Arrays.equals(docx, content.copyOriginalBytes()) && ("কলম " + MIDDLE).equals(content.extractedText())
                    && state(root).settings().get(docxName).equals(docxSelection), "DOCX setting changed in mixed metadata");
        }
        System.out.println("PASS byte-identical legacy IBT1 DOCX encoding and mixed DOC/DOCX reopen");
    }

    private static void persistence(Path root, LegacyDocAdapter worker, BijoyRequest.Selection selected,
                                    BijoyRequest.Selection next) throws Exception {
        try (var store = DocumentStore.openMixed(root)) {
            expect(IllegalArgumentException.class, () -> store.add(NAME, ORIGINAL));
            expect(IllegalArgumentException.class, () -> store.addBijoyDoc(NAME, ORIGINAL, selected));
        }
        try (var store = open(root, worker)) {
            store.addBijoyDoc(NAME, ORIGINAL, selected);
            verify(root, store, ORIGINAL, EXPECTED);
            var engine = store.getSearchEngine();
            check(engine.search("আমি").size() == 1 && engine.searchPhrase("আমি বই").size() == 1
                    && engine.searchBoolean("বাংলা AND বই AND English").size() == 1
                    && engine.search("Avwg").isEmpty(), "index did not use converted Unicode");
            check(store.listDocumentNames().equals(List.of(NAME))
                    && engine.search("explicit-ranges").isEmpty(), "metadata was indexed");
            var state = state(root);
            check(state.pending() == null
                    && state.settings().equals(Map.of(NAME, new ManagedBijoyMetadata.DocSelection(selected))),
                    "selection did not round-trip");
            check(Arrays.equals(Files.readAllBytes(settings(root)), ManagedBijoyMetadata.encode(state)),
                    "metadata encoding is not deterministic");
            store.reload();
            verify(root, store, ORIGINAL, EXPECTED);
        }
        expect(IOException.class, () -> DocumentStore.openMixed(root));
        try (var store = open(root, worker)) {
            verify(root, store, ORIGINAL, EXPECTED);
            var subset = new BijoyRequest.Selection(next.binding(), List.of(next.groups().getLast()));
            store.replaceBijoyDoc(NAME, NEXT, subset);
            verify(root, store, NEXT, "Kjg\n" + MIDDLE + "\nআমি");
        }
        try (var store = open(root, worker)) {
            verify(root, store, NEXT, "Kjg\n" + MIDDLE + "\nআমি");
            store.replace(NAME, NEXT);
            store.reload();
            verify(root, store, NEXT, DEFAULT_NEXT);
            check(state(root).settings().isEmpty(), "ordinary replacement retained the selection");
            store.replaceBijoyDoc(NAME, NEXT, next);
            store.delete(NAME);
            store.reload();
            check(store.listDocumentNames().isEmpty() && state(root).settings().isEmpty()
                    && !Files.exists(root.resolve(NAME)), "delete kept the original or settings");
        }
        System.out.println("PASS persistent selection subset, reload/restart, Unicode lookup, original bytes and metadata exclusion");
    }

    private static void invalidMetadata(Path root, LegacyDocAdapter worker, BijoyRequest.Selection selected)
            throws Exception {
        seed(root, worker, selected);
        try (var store = open(root, worker)) {
            expect(IllegalArgumentException.class, () -> store.addBijoyDoc("wrong.docx", ORIGINAL, selected));
            byte[] saved = Files.readAllBytes(settings(root));
            var oldDocx = new DocxBijoySelection.Selection(selected.binding(), DocxBijoySelection.CONVERTER_VERSION,
                    List.of(0));
            byte[] wrongSelection = ManagedBijoyMetadata.encode(
                    new ManagedBijoyMetadata.State(Map.of(NAME, oldDocx), null));
            var validDoc = new ManagedBijoyMetadata.DocSelection(selected);
            var wrongPending = new ManagedBijoyMetadata.Pending(NAME, ManagedBijoyMetadata.fingerprint(ORIGINAL),
                    ManagedBijoyMetadata.fingerprint(NEXT), oldDocx);
            for (byte[] invalid : List.of(wrongSelection,
                    ManagedBijoyMetadata.encode(new ManagedBijoyMetadata.State(Map.of(NAME, validDoc), wrongPending)),
                    Arrays.copyOf(saved, saved.length - 1), replaceTag(saved, "DOC"),
                    replaceTag(saved, validDoc.converterVersion()), replaceTag(saved, validDoc.mappingVersion()))) {
                Files.write(settings(root), invalid);
                expect(IOException.class, store::reload);
                verify(root, store, ORIGINAL, EXPECTED);
                check(Arrays.equals(invalid, Files.readAllBytes(settings(root))), "invalid metadata was rewritten");
            }
            Files.write(settings(root), saved);
            Files.write(root.resolve(NAME), NEXT);
            rejectExtraction(DocumentExtractionException.Reason.DOC_INVALID_CONVERSION_SELECTION, store::reload);
            check(Arrays.equals(NEXT, Files.readAllBytes(root.resolve(NAME))), "stale original was changed");
            verifySnapshot(store, ORIGINAL, EXPECTED);
            Files.write(root.resolve(NAME), ORIGINAL);
            store.reload();
        }
        System.out.println("PASS malformed records, wrong selection formats, version mismatches and stale stored binding");
    }

    private static void failures(Path root, LegacyDocAdapter worker, BijoyRequest.Selection selected,
                                 BijoyRequest.Selection next, BijoyRequest.Selection unsupported,
                                 SyntheticLaunch launch) throws Exception {
        seed(root, worker, selected);
        try (var store = open(root, worker)) {
            byte[] saved = Files.readAllBytes(settings(root));
            rejectExtraction(DocumentExtractionException.Reason.DOC_INVALID_CONVERSION_SELECTION,
                    () -> store.replaceBijoyDoc(NAME, NEXT, selected));
            var partial = new BijoyRequest.Selection(selected.binding(), List.of(new BijoyRequest.Group(0, 1)));
            rejectExtraction(DocumentExtractionException.Reason.DOC_INVALID_CONVERSION_SELECTION,
                    () -> store.replaceBijoyDoc(NAME, ORIGINAL, partial));
            rejectExtraction(DocumentExtractionException.Reason.DOC_CONVERSION_FAILURE,
                    () -> store.replaceBijoyDoc(NAME, UNSUPPORTED, unsupported));
            launch.fail = true;
            try {
                rejectExtraction(DocumentExtractionException.Reason.DOC_PARSER_FAILURE,
                        () -> store.replaceBijoyDoc(NAME, NEXT, next));
                rejectExtraction(DocumentExtractionException.Reason.DOC_PARSER_FAILURE, store::reload);
            } finally { launch.fail = false; }
            verify(root, store, ORIGINAL, EXPECTED);
            check(Arrays.equals(saved, Files.readAllBytes(settings(root))), "failed conversion changed metadata");
        }
        System.out.println("PASS stale and partial range rejection, unresolved conversion, worker failure and snapshot retention");
    }

    private static void rollback(Path root, LegacyDocAdapter worker, BijoyRequest.Selection selected,
                                 BijoyRequest.Selection next) throws Exception {
        seed(root, worker, selected);
        byte[] saved = Files.readAllBytes(settings(root));
        try (var store = withHook(root, worker, () -> { throw new IOException("post-move failure"); })) {
            expect(IOException.class, () -> store.replaceBijoyDoc(NAME, NEXT, next));
            verify(root, store, ORIGINAL, EXPECTED);
            check(Arrays.equals(saved, Files.readAllBytes(settings(root))), "rollback changed metadata");
        }
        try (var store = open(root, worker)) { verify(root, store, ORIGINAL, EXPECTED); }
        System.out.println("PASS post-move rollback restores original, selection and published snapshot");
    }

    private static void recover(Path base, LegacyDocAdapter worker, BijoyRequest.Selection selected,
                                BijoyRequest.Selection next, SyntheticLaunch launch) throws Exception {
        for (boolean after : List.of(false, true)) {
            Path root = base.resolve("recovery-" + after);
            seed(root, worker, selected);
            var hook = new DocumentStore.AfterMove() {
                public void beforeOriginalMove() { if (!after) { throw new InterruptedPublication(); } }
                public void verify() { if (after) { throw new InterruptedPublication(); } }
            };
            byte[] visible = after ? NEXT : ORIGINAL;
            try (var store = withHook(root, worker, hook)) {
                expect(InterruptedPublication.class, () -> store.replaceBijoyDoc(NAME, NEXT, next));
                verifySnapshot(store, ORIGINAL, EXPECTED);
            }
            byte[] pending = Files.readAllBytes(settings(root));
            check(state(root).pending() != null, "missing pending record");
            if (after) {
                launch.fail = true;
                try { expect(IOException.class, () -> open(root, worker)); }
                finally { launch.fail = false; }
                check(Arrays.equals(pending, Files.readAllBytes(settings(root)))
                        && Arrays.equals(visible, Files.readAllBytes(root.resolve(NAME))),
                        "failed recovery changed the journal or original");
                Files.write(root.resolve(NAME), UNSUPPORTED);
                expect(IOException.class, () -> open(root, worker));
                check(Arrays.equals(pending, Files.readAllBytes(settings(root))), "digest mismatch settled the journal");
                Files.write(root.resolve(NAME), visible);
            }
            try (var store = open(root, worker)) {
                verify(root, store, visible, after ? NEXT_EXPECTED : EXPECTED);
                var state = state(root);
                check(state.pending() == null && state.settings().get(NAME)
                        .equals(new ManagedBijoyMetadata.DocSelection(after ? next : selected)), "wrong recovered settings");
            }
        }
        System.out.println("PASS recovery before/after move, worker-unavailable retry and mismatched-original refusal");
    }

    private static void seed(Path root, LegacyDocAdapter worker, BijoyRequest.Selection selected) throws IOException {
        try (var store = open(root, worker)) { store.addBijoyDoc(NAME, ORIGINAL, selected); }
    }

    private static DocumentStore open(Path root, LegacyDocAdapter worker) throws IOException {
        return DocumentStore.openRestrictedDoc(root, DocumentStore.DEFAULT_MAX_DOCUMENT_BYTES, worker);
    }

    private static DocumentStore withHook(Path root, LegacyDocAdapter worker, DocumentStore.AfterMove hook)
            throws IOException {
        return new DocumentStore(root, DocumentStore.DEFAULT_MAX_DOCUMENT_BYTES,
                DocumentStore.Admission.RESTRICTED_DOC, hook, worker);
    }

    private static LegacyDocAdapter worker(DocWorkerBundle bundle, Path staging, SyntheticLaunch launch)
            throws IOException {
        return new LegacyDocAdapter(bundle, new DocWorkerSupervisor(bundle.java(), staging, launch));
    }

    private static byte[] fixture(String first, String last) {
        return (first + "\r" + MIDDLE + "\r" + last + "\r").getBytes(StandardCharsets.UTF_8);
    }

    private static Path settings(Path root) { return root.resolve(".iit-store/bijoy-settings"); }

    private static ManagedBijoyMetadata.State state(Path root) throws IOException {
        return ManagedBijoyMetadata.decode(Files.readAllBytes(settings(root)));
    }

    private static byte[] replaceTag(byte[] saved, String tag) {
        String encoded = new String(saved, StandardCharsets.ISO_8859_1);
        check(encoded.contains(tag), "version was not persisted");
        return encoded.replace(tag, "X" + tag.substring(1)).getBytes(StandardCharsets.ISO_8859_1);
    }

    private static void verify(Path root, DocumentStore store, byte[] bytes, String text) throws IOException {
        verifySnapshot(store, bytes, text);
        check(Arrays.equals(bytes, Files.readAllBytes(root.resolve(NAME))), "visible original bytes differ");
    }

    private static void verifySnapshot(DocumentStore store, byte[] bytes, String text) {
        var engine = store.getSearchEngine();
        var content = engine.findIndexedContent(NAME);
        check(content.format() == DocumentFormat.DOC && text.equals(content.extractedText())
                && Arrays.equals(bytes, engine.getIndexedDocumentBytes(NAME)), "published DOC representation differs");
    }

    private static void rejectExtraction(DocumentExtractionException.Reason reason, Action action) throws Exception {
        var failure = expect(DocumentExtractionException.class, action);
        check(reason == failure.reason(), "unexpected worker result: " + failure.reason());
    }

    private static void check(boolean condition, String message) {
        if (!condition) { throw new AssertionError(message); }
    }

    private static <T extends Throwable> T expect(Class<T> type, Action action) throws Exception {
        try { action.run(); }
        catch (Throwable failure) {
            if (type.isInstance(failure)) { return type.cast(failure); }
            throw failure;
        }
        throw new AssertionError("Expected " + type.getSimpleName());
    }

    private static final class SyntheticLaunch implements DocWorkerSupervisor.Hooks {
        private final Path classes;
        volatile boolean fail;

        SyntheticLaunch(Path classes) { this.classes = classes; }

        @Override
        public Process start(ProcessBuilder builder) throws IOException {
            if (fail) { throw new IOException("injected worker launch failure"); }
            var command = builder.command();
            int cp = command.indexOf("-cp") + 1;
            check(cp > 0 && command.get(cp + 1).equals("edu.du.iit.spl1.docworker.LegacyDocChild"), "worker launch");
            command.set(cp, command.get(cp) + File.pathSeparator + classes);
            command.set(cp + 1, "edu.du.iit.spl1.docworker.ManagedBijoyDocTestChild");
            return builder.start();
        }
    }

    private static final class InterruptedPublication extends Error {}
    private interface Action { void run() throws Exception; }
}
