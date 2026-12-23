import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

final class ManagedBijoyDocumentTests {
    private static final String NAME = "legacy.docx";
    private static final String EXPECTED = "আমি বই পড়ি। English বাংলা";
    private static final String NEW_EXPECTED = "কলম English বাংলা";

    public static void main(String[] args) throws Exception {
        byte[] original = DocxTextExtractorTests.bijoyManagedFixture("Avwg eB cwo|");
        byte[] next = DocxTextExtractorTests.bijoyManagedFixture("Kjg");
        var selection = select(original);
        var nextSelection = select(next);
        inCollection(root -> {
            Files.writeString(root.resolve("ordinary.txt"), "existing document");
            try (var store = DocumentStore.openMixed(root)) {
                expect(IllegalArgumentException.class, () -> store.add("blocked.doc", original));
                store.addBijoyDocx(NAME, original, selection);
                verify(store, original, EXPECTED);
                var engine = store.getSearchEngine();
                check(engine.search("আমি").size() == 1 && engine.searchPhrase("আমি বই").size() == 1
                        && engine.searchBoolean("বাংলা AND বই AND English").size() == 1, "Unicode retrieval");
                check(engine.search("existing").size() == 1 && engine.search("explicit-groups").isEmpty()
                        && store.listDocumentNames().equals(List.of(NAME, "ordinary.txt")), "metadata exclusion");
                store.reload();
                verify(store, original, EXPECTED);
            }
            try (var store = DocumentStore.openMixed(root)) {
                verify(store, original, EXPECTED);
                expect(IllegalArgumentException.class, () -> store.replaceBijoyDocx(NAME, next, selection));
                expect(IllegalArgumentException.class,
                        () -> new DocxBijoySelection.Selection(selection.binding(), "future", List.of(0)));
                byte[] unsupported = DocxTextExtractorTests.bijoyManagedFixture("t");
                expect(DocumentExtractionException.class,
                        () -> store.addBijoyDocx("unsupported.docx", unsupported, select(unsupported)));
                expect(DocumentExtractionException.class,
                        () -> store.replaceBijoyDocx(NAME, unsupported, select(unsupported)));
                verify(store, original, EXPECTED);
                check(!Files.exists(root.resolve("unsupported.docx")), "failed ingest wrote an original");
                store.replace(NAME, next);
                verify(store, next, "Kjg English বাংলা");
            }
            try (var store = DocumentStore.openMixed(root)) {
                verify(store, next, "Kjg English বাংলা");
                store.replaceBijoyDocx(NAME, next, nextSelection);
                verify(store, next, NEW_EXPECTED);
                store.delete(NAME);
                store.reload();
                check(store.listDocumentNames().equals(List.of("ordinary.txt")), "delete retained conversion settings");
            }
        });
        System.out.println("PASS managed ingestion, Unicode retrieval, rebuild, persistence and explicit replacement");
        expandedMetadata();

        inCollection(root -> {
            seed(root, original, selection);
            var injected = new IOException("injected post-move failure");
            try (var store = withHook(root, () -> { throw injected; })) {
                var failure = expect(IOException.class, () -> store.replaceBijoyDocx(NAME, next, nextSelection));
                if (failure.getCause() != injected || failure.getSuppressed().length != 0) {
                    throw new AssertionError("Post-move rollback did not complete as expected", failure);
                }
                verify(store, original, EXPECTED);
            }
            try (var store = DocumentStore.openMixed(root)) { verify(store, original, EXPECTED); }
        });
        System.out.println("PASS replacement rolls back original, settings and index after post-move failure");

        for (boolean after : List.of(false, true)) {
            inCollection(root -> {
                seed(root, original, selection);
                var hook = new DocumentStore.AfterMove() {
                    public void beforeOriginalMove() { if (!after) { throw new InterruptedPublication(); } }
                    public void verify() { if (after) { throw new InterruptedPublication(); } }
                };
                try (var store = withHook(root, hook)) {
                    expect(InterruptedPublication.class, () -> store.replaceBijoyDocx(NAME, next, nextSelection));
                    verify(store, original, EXPECTED);
                }
                try (var store = DocumentStore.openMixed(root)) {
                    verify(store, after ? next : original, after ? NEW_EXPECTED : EXPECTED);
                    store.reload();
                    verify(store, after ? next : original, after ? NEW_EXPECTED : EXPECTED);
                }
            });
        }
        System.out.println("PASS interrupted publication before and after original move");

        inCollection(root -> {
            try (var store = DocumentStore.openMixed(root)) { store.add(NAME, original); }
            var hook = new DocumentStore.AfterMove() {
                public void beforeOriginalMove() { throw new InterruptedPublication(); }
                public void verify() {}
            };
            try (var store = withHook(root, hook)) {
                expect(InterruptedPublication.class, () -> store.replaceBijoyDocx(NAME, original, selection));
                verify(store, original, "Avwg eB cwo| English বাংলা");
            }
            try (var store = DocumentStore.openMixed(root)) { verify(store, original, EXPECTED); }
        });
        System.out.println("PASS interrupted same-byte update settles the new selection");

        inCollection(root -> {
            seed(root, original, selection);
            Path settings = root.resolve(".iit-store/bijoy-settings");
            byte[] saved = Files.readAllBytes(settings);
            try (var store = DocumentStore.openMixed(root)) {
                Files.write(root.resolve(NAME), next);
                expect(IOException.class, store::reload);
                verify(store, original, EXPECTED);
                Files.write(root.resolve(NAME), original);
                Files.write(settings, new byte[]{0});
                expect(IOException.class, store::reload);
                verify(store, original, EXPECTED);
                String encoded = new String(saved, StandardCharsets.ISO_8859_1);
                String version = DocxBijoySelection.CONVERTER_VERSION;
                check(encoded.contains(version), "persisted converter version is absent");
                Files.write(settings, encoded.replace(version, "X" + version.substring(1))
                        .getBytes(StandardCharsets.ISO_8859_1));
                expect(IOException.class, store::reload);
                verify(store, original, EXPECTED);
                Files.write(settings, saved);
                store.reload();
                verify(store, original, EXPECTED);
            }
            Files.delete(settings);
            expect(IOException.class, () -> DocumentStore.openMixed(root));
        });
        System.out.println("PASS stale, malformed, incompatible and missing stored metadata fail closed");
    }

    private static void expandedMetadata() throws Exception {
        byte[] original = DocxTextExtractorTests.bijoyCapacityFixture(512, true);
        byte[] replacement = DocxTextExtractorTests.bijoyCapacityFixture(512, false);
        var ids = java.util.stream.IntStream.range(0, 512).boxed().toList();
        var all = new DocxBijoySelection.Selection(DocxBijoySelection.discover(original).binding(),
                DocxBijoySelection.CONVERTER_VERSION, ids);
        var partial = new DocxBijoySelection.Selection(DocxBijoySelection.discover(replacement).binding(),
                DocxBijoySelection.CONVERTER_VERSION, List.of(511));
        String canonical = DocxBijoySelection.extract(original, all);
        String changed = DocxBijoySelection.extract(replacement, partial);
        inCollection(root -> {
            try (var store = DocumentStore.openMixed(root)) {
                store.addBijoyDocx(NAME, original, all);
                store.reload();
                verify(store, original, canonical);
            }
            try (var store = DocumentStore.openMixed(root);
                 var review = new BijoyAdminSession(store, null)) {
                verify(store, original, canonical);
                var found = review.discover(NAME, true, new java.io.ByteArrayInputStream(replacement));
                check(review.previewCanonical(found.id(), partial.groups()).equals(changed), "replacement preview");
                review.commit(found.id(), partial.groups());
                verify(store, replacement, changed);
            }
            try (var store = DocumentStore.openMixed(root)) {
                verify(store, replacement, changed);
                store.delete(NAME);
                store.reload();
                check(store.listDocumentNames().isEmpty(), "expanded metadata deletion");
            }
        });
        var settings = new java.util.TreeMap<String, ManagedBijoyMetadata.Selection>();
        for (int i = 0; i < 100; i++) {
            String suffix = i + ".docx";
            settings.put("\u0985".repeat(255 - suffix.length()) + suffix, all);
        }
        var journal = new ManagedBijoyMetadata.Pending(settings.firstKey(), "a".repeat(64), "b".repeat(64), all);
        var state = new ManagedBijoyMetadata.State(settings, journal);
        byte[] encoded = ManagedBijoyMetadata.encode(state);
        check(ManagedBijoyMetadata.decode(encoded).equals(state), "maximum DOCX metadata round trip");
        var compact = new java.util.TreeMap<String, ManagedBijoyMetadata.Selection>();
        var oneGroup = new DocxBijoySelection.Selection(all.binding(), all.converterVersion(), List.of(0));
        for (int i = 0; i < 250; i++) { compact.put("doc-" + i + ".docx", oneGroup); }
        var largerState = new ManagedBijoyMetadata.State(compact, null);
        check(ManagedBijoyMetadata.decode(ManagedBijoyMetadata.encode(largerState)).equals(largerState),
                "250 compact selections round trip");
        compact.replaceAll((name, selection) -> all);
        expect(DocumentStore.CollectionLimitException.class,
                () -> ManagedBijoyMetadata.encode(new ManagedBijoyMetadata.State(compact, null)));
        var ranges = java.util.stream.IntStream.range(0, 257)
                .mapToObj(i -> new edu.du.iit.spl1.docworker.protocol.BijoyRequest.Group(i, i + 1)).toList();
        var legacy = new edu.du.iit.spl1.docworker.protocol.BijoyRequest.Selection("a".repeat(64),
                ranges.subList(0, 256));
        check(edu.du.iit.spl1.docworker.protocol.BijoyRequest.Selection.readDiscovery(legacy.discoveryPayload())
                .equals(legacy), "256 DOC ranges accepted");
        expect(IllegalArgumentException.class, () ->
                new edu.du.iit.spl1.docworker.protocol.BijoyRequest.Selection("a".repeat(64), ranges));
        System.out.println("PASS expanded DOCX reload, restart, replacement and metadata budget (" + encoded.length
                + " bytes), plus unchanged DOC range limit");
    }

    private static DocxBijoySelection.Selection select(byte[] bytes) throws IOException {
        return new DocxBijoySelection.Selection(DocxBijoySelection.discover(bytes).binding(),
                DocxBijoySelection.CONVERTER_VERSION, List.of(0));
    }

    private static void seed(Path root, byte[] bytes, DocxBijoySelection.Selection selection) throws IOException {
        try (var store = DocumentStore.openMixed(root)) { store.addBijoyDocx(NAME, bytes, selection); }
    }

    private static DocumentStore withHook(Path root, DocumentStore.AfterMove hook) throws IOException {
        return new DocumentStore(root, DocumentStore.DEFAULT_MAX_DOCUMENT_BYTES, DocumentStore.Admission.MIXED, hook);
    }

    private static void verify(DocumentStore store, byte[] bytes, String expected) {
        IndexedContent result = store.getSearchEngine().findIndexedContent(NAME);
        check(expected.equals(result.extractedText()) && Arrays.equals(bytes, result.copyOriginalBytes()),
                "published canonical text or original differs");
    }

    private static void check(boolean result, String message) {
        if (!result) { throw new AssertionError(message); }
    }

    private static <T extends Throwable> T expect(Class<T> type, Action task) throws Exception {
        try { task.run(); }
        catch (Throwable failure) {
            if (type.isInstance(failure)) { return type.cast(failure); }
            throw failure;
        }
        throw new AssertionError("Expected " + type.getSimpleName());
    }

    private static void inCollection(CollectionAction test) throws Exception {
        Path root = Files.createTempDirectory("managed-bijoy-");
        try (AutoCloseable cleanup = () -> deleteCollection(root)) { test.run(root); }
    }

    private static void deleteCollection(Path root) throws IOException {
        List<Path> cleanup;
        try (var paths = Files.walk(root)) {
            cleanup = paths.sorted(Comparator.reverseOrder()).toList();
        }
        for (Path path : cleanup) { Files.delete(path); }
    }

    private static final class InterruptedPublication extends Error {}
    private interface Action { void run() throws Exception; }
    private interface CollectionAction { void run(Path root) throws Exception; }
}
