import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

final class DocumentOrganizationTests {
    private static int passed;
    private static final String FIRST = "01-harbor.txt";
    private static final String SECOND = "02-lantern.txt";
    private static final String RENAMED = "03-reading.txt";
    private static final byte[] TEXT = utf8("harbor lantern বাংলা");

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("organization-tests-");
        try {
            if (args.length == 1) {
                realOcr(root.resolve("ocr"), Path.of(args[0]));
                return;
            }
            lifecycle(root.resolve("lifecycle"));
            failures(root.resolve("failures"));
            initializationRecovery(root.resolve("initialization"));
            manifestIntegrity(root.resolve("integrity"));
            retrievalLimits(root.resolve("limits"));
            bijoy(root.resolve("bijoy"));
            System.out.println("Document organization: total passed: " + passed + "; total failed: 0");
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) { Files.delete(path); }
            }
        }
    }

    private static void manifestIntegrity(Path root) throws Exception {
        Files.createDirectory(root);
        Path original = Files.write(root.resolve(FIRST), TEXT);
        Path work = root.resolve(".iit-store");
        Path manifest = work.resolve(OrganizationManifest.FILE);
        Path marker = work.resolve(OrganizationManifest.INITIALIZED);
        Path stage = work.resolve(OrganizationManifest.STAGED);
        String category;
        try (var store = new DocumentStore(root)) {
            store.createCategory("Library");
            category = category(store, "Library");
            store.assignOrganization(FIRST, category, List.of("draft"));
        }
        byte[] valid = Files.readAllBytes(manifest);
        byte[] record = Files.readAllBytes(marker);
        String originalDigest = digest(original);
        for (String label : List.of("Library", "draft")) {
            byte[] altered = valid.clone();
            int offset = new String(valid, StandardCharsets.ISO_8859_1).indexOf(label);
            if (offset < 0) { throw new AssertionError("Missing fixture text " + label); }
            altered[offset] ^= 1;
            OrganizationManifest.decode(altered, true, true);
            Files.write(manifest, altered);
            var before = fileDigests(root);
            rejects(OrganizationManifest.RecoveryException.class, () -> new DocumentStore(root).close());
            check(fileDigests(root).equals(before), "Structurally valid one-byte " + label + " change fails the digest check");
        }
        byte[] unsupported = valid.clone();
        unsupported[7] = 99;
        for (byte[] invalid : List.of(utf8("{invalid json"), unsupported)) {
            installManifest(manifest, invalid);
            var before = fileDigests(root);
            rejects(OrganizationManifest.RecoveryException.class, () -> new DocumentStore(root).close());
            check(fileDigests(root).equals(before), "Matching digest does not bypass format and version validation");
        }
        Files.write(manifest, valid);
        Files.write(marker, record);
        byte[] next;
        try (var store = new DocumentStore(root)) {
            var previous = org(store);
            check(previous.entry(FIRST).tags().equals(List.of("draft")) && digest(original).equals(originalDigest),
                    "Matching saved manifest and record restore metadata and original");
            next = OrganizationManifest.encode(new OrganizationManifest.State(previous.renameCategory(category, "Archive"), null));
        }
        var transaction = new OrganizationManifest.Integrity(ManagedBijoyMetadata.fingerprint(valid),
                ManagedBijoyMetadata.fingerprint(next));
        Files.write(stage, next);
        Files.write(marker, transaction.encode());
        try (var store = new DocumentStore(root)) {
            check(org(store).categories().get(category).equals("Library"), "Interrupted publication before the move retains old metadata");
        }
        Files.move(stage, manifest, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        try (var store = new DocumentStore(root)) {
            check(org(store).categories().get(category).equals("Archive"), "Interrupted publication after the move retains new metadata");
            store.renameCategory(category, "Reading");
        }
        try (var store = new DocumentStore(root)) {
            check(org(store).categories().get(category).equals("Reading")
                    && org(store).entry(FIRST).tags().equals(List.of("draft")) && digest(original).equals(originalDigest),
                    "Normal update after recovery preserves tags and original across restart");
        }
    }

    private static void installManifest(Path manifest, byte[] bytes) throws IOException {
        Files.write(manifest, bytes);
        Files.write(manifest.resolveSibling(OrganizationManifest.INITIALIZED),
                new OrganizationManifest.Integrity(ManagedBijoyMetadata.fingerprint(bytes), null).encode());
    }

    private static void initializationRecovery(Path root) throws Exception {
        Files.createDirectory(root);
        Path original = Files.write(root.resolve(FIRST), TEXT);
        String originalDigest = digest(original);
        Path work = root.resolve(".iit-store");
        Path manifest = work.resolve(OrganizationManifest.FILE);
        Path marker = work.resolve(OrganizationManifest.INITIALIZED);
        Path staged = work.resolve(OrganizationManifest.STAGED);
        String category;
        byte[] backup;
        byte[] markerBackup;
        try (var store = new DocumentStore(root)) {
            check(org(store).entry(FIRST).equals(DocumentOrganization.UNASSIGNED)
                    && Files.notExists(manifest) && Files.notExists(marker), "Legacy open leaves organization uninitialized");
        }
        Files.write(staged, new byte[]{1, 2});
        try (var store = new DocumentStore(root)) {
            check(org(store).entries().isEmpty() && Files.readAllBytes(staged).length == 2,
                    "Partial bootstrap staging is ignored and preserved");
        }
        Files.write(manifest, OrganizationManifest.bootstrap());
        try (var store = new DocumentStore(root)) {
            check(Files.exists(marker) && org(store).entries().isEmpty(), "Interrupted empty bootstrap adopts the valid manifest");
            store.createCategory("Library");
            category = category(store, "Library");
            store.assignOrganization(FIRST, category, List.of("draft"));
            backup = Files.readAllBytes(manifest);
            markerBackup = Files.readAllBytes(marker);
            var snapshot = store.getSearchEngine().snapshot();
            Files.delete(manifest);
            var missing = fileDigests(root, false);
            rejects(OrganizationManifest.RecoveryException.class, () -> store.createCategory("Overwrite"));
            rejects(OrganizationManifest.RecoveryException.class, store::reload);
            check(fileDigests(root, false).equals(missing) && store.getSearchEngine().snapshot() == snapshot,
                    "Missing manifest blocks mutation and reload without changing files or the published index");
        }
        var missing = fileDigests(root);
        rejects(OrganizationManifest.RecoveryException.class, () -> new DocumentStore(root).close());
        check(fileDigests(root).equals(missing), "Initialized collection fails startup without changing originals or bookkeeping");
        Files.write(manifest, backup);
        Files.delete(marker);
        var withoutMarker = fileDigests(root);
        rejects(OrganizationManifest.RecoveryException.class, () -> new DocumentStore(root).close());
        check(fileDigests(root).equals(withoutMarker), "Version 3 manifest requires its integrity record");
        Files.write(marker, new byte[]{99});
        var invalidMarker = fileDigests(root);
        rejects(OrganizationManifest.RecoveryException.class, () -> new DocumentStore(root).close());
        check(fileDigests(root).equals(invalidMarker), "Unsupported initialization marker fails without changing files");
        Files.write(marker, markerBackup);
        try (var store = new DocumentStore(root)) {
            check(org(store).entry(FIRST).equals(new DocumentOrganization.Entry(category, List.of("draft")))
                    && digest(original).equals(originalDigest), "Verified matching manifest restores category and tags without changing original SHA-256");
        }
        // The accepted Phase 9D candidate used the same payload with a version 1 header.
        byte[] legacyManifest = backup.clone();
        legacyManifest[7] = 1;
        Files.write(manifest, legacyManifest);
        Files.delete(marker);
        try (var store = new DocumentStore(root)) {
            check(Files.exists(marker) && Arrays.equals(legacyManifest, Files.readAllBytes(manifest))
                    && org(store).entry(FIRST).tags().equals(List.of("draft")), "Valid version 1 collection is adopted without rewriting its data");
        }
    }

    private static Map<String, String> fileDigests(Path root) throws IOException {
        return fileDigests(root, true);
    }

    private static Map<String, String> fileDigests(Path root, boolean includeLock) throws IOException {
        var digests = new java.util.TreeMap<String, String>();
        try (var paths = Files.walk(root)) {
            for (Path path : paths.filter(Files::isRegularFile).toList()) {
                // Windows byte-range locks block a separate read while the store owns this file.
                if (!includeLock && path.equals(root.resolve(".iit-store/lock"))) { continue; }
                digests.put(root.relativize(path).toString(), digest(path));
            }
        }
        return digests;
    }

    private static String digest(Path path) throws IOException {
        return ManagedBijoyMetadata.fingerprint(Files.readAllBytes(path));
    }

    private static void lifecycle(Path root) throws Exception {
        Files.createDirectory(root);
        Files.write(root.resolve(FIRST), utf8("harbor lantern বাংলা harbor harbor harbor"));
        Files.write(root.resolve(SECOND), TEXT);
        String category;
        try (var store = new DocumentStore(root)) {
            var engine = store.getSearchEngine();
            check(engine.search("harbor", DocumentOrganization.DEFAULT).size() == 2
                    && !Files.exists(root.resolve(".iit-store/organization")), "Legacy native collection defaults without rewriting");
            rejects(IllegalArgumentException.class, () -> store.createCategory(" \n "));
            rejects(IllegalArgumentException.class, () -> store.createCategory("a".repeat(65)));
            rejects(IllegalArgumentException.class, () -> store.createCategory("bad\u202elabel"));
            rejects(IllegalArgumentException.class, () -> store.deleteCategory(DocumentOrganization.DEFAULT));
            store.createCategory(" Cafe\u0301 ");
            rejects(IllegalArgumentException.class, () -> store.createCategory("CAFÉ"));
            category = category(store, "Café");
            store.createCategory("Empty");
            String empty = category(store, "Empty");
            var old = engine.snapshot();
            store.assignOrganization(SECOND, category, List.of(" Draft ", "draft", "বাংলা", "Cafe\u0301", "CAFÉ"));
            check(engine.snapshot().find(SECOND) == old.find(SECOND) && old.organization().entry(SECOND).tags().isEmpty(),
                    "Metadata-only publication reuses indexed content and preserves previous generation");
            check(org(store).entry(SECOND).tags().equals(List.of("Draft", "বাংলা", "Café")), "Unicode NFC and case collisions preserve first tag");
            rejects(IllegalArgumentException.class, () -> store.assignOrganization(SECOND, category, java.util.Collections.nCopies(13, "tag")));
            rejects(IllegalArgumentException.class, () -> store.assignOrganization(SECOND, category, List.of("x".repeat(33))));
            rejects(IllegalArgumentException.class, () -> store.deleteCategory(category));
            check(engine.searchTopK("harbor বাংলা", 1).getFirst().getDocument().getFilename().equals(FIRST),
                    "Global Top 1 is deliberately outside the requested category");
            var unfiltered = engine.search("harbor বাংলা");
            var filtered = engine.searchTopK("harbor বাংলা", 1, category).getFirst();
            check(filtered.getDocument().getFilename().equals(SECOND) && filtered.getScore() == unfiltered.get(1).getScore()
                    && engine.search("harbor বাংলা", category).size() == 1, "Keyword filter precedes heap selection with global TF-IDF");
            check(engine.searchPhrase("lantern বাংলা", category).getFirst().getFilename().equals(SECOND)
                    && engine.searchBoolean("lantern AND বাংলা", category).getFirst().getFilename().equals(SECOND),
                    "Phrase and Boolean apply mixed-language eligibility");
            for (var mode : ClassicalRetrieval.Mode.values()) {
                String query = switch (mode) { case FUZZY -> "harbr বাংলা"; case PREFIX -> "har বাংলা"; case SUBSTRING -> "arb বাংলা"; };
                var all = engine.searchClassical(query, mode, 1);
                var selected = engine.searchClassical(query, mode, 1, category);
                check(all.hits().getFirst().document().getFilename().equals(FIRST)
                        && selected.hits().getFirst().document().getFilename().equals(SECOND)
                        && selected.hits().getFirst().matchedTerms().contains("harbor")
                        && selected.counts().equals(all.counts()), mode + " filters before Top-K and preserves work counts");
            }
            check(engine.search("harbor", empty).isEmpty()
                    && engine.search("Draft", category).isEmpty(), "Empty category and tags outside the index");
            store.deleteCategory(empty);
            rejects(IllegalArgumentException.class, () -> engine.search("harbor", empty));
            store.renameCategory(category, "পাঠাগার");
            check(category(store, "পাঠাগার").equals(category), "Rename keeps stable category identity");
            rejects(IllegalArgumentException.class, () -> store.rename(SECOND, "../escape.txt"));
            rejects(IllegalArgumentException.class, () -> store.rename(SECOND, "reading.pdf"));
            rejects(java.nio.file.FileAlreadyExistsException.class, () -> store.rename(SECOND, FIRST.toUpperCase(java.util.Locale.ROOT)));
            store.rename(SECOND, RENAMED);
            check(engine.findIndexedContent(SECOND) == null && Arrays.equals(TEXT, engine.getIndexedDocumentBytes(RENAMED))
                    && engine.findIndexedContent(RENAMED).extractedText().equals(new String(TEXT, StandardCharsets.UTF_8))
                    && org(store).entry(RENAMED).category().equals(category), "Rename preserves bytes, text and category; old lookup is stale");
        }
        try (var store = new DocumentStore(root)) {
            check(org(store).entry(RENAMED).tags().equals(List.of("Draft", "বাংলা", "Café"))
                    && category(store, "পাঠাগার").equals(category), "Committed rename journal settles on restart");
            store.replace(RENAMED, utf8("harbor replacement"));
            check(org(store).entry(RENAMED).category().equals(category) && org(store).entry(RENAMED).tags().size() == 3,
                    "Replacement retains category and tags");
            store.assignOrganization(RENAMED, DocumentOrganization.DEFAULT, List.of("বাংলা"));
            store.deleteCategory(category);
            store.delete(RENAMED);
        }
        try (var store = new DocumentStore(root)) {
            store.add(RENAMED, TEXT);
            check(org(store).entry(RENAMED).equals(DocumentOrganization.UNASSIGNED), "Deletion journal removes metadata before a filename can be reused");
        }
    }

    private static void failures(Path root) throws Exception {
        AtomicBoolean fail = new AtomicBoolean();
        String category;
        Path manifest = root.resolve(".iit-store/organization");
        try (var store = new DocumentStore(root, 1024, DocumentStore.Admission.TXT_ONLY, () -> {
            if (fail.get()) { throw new IOException("Injected post-move failure"); }
        })) {
            store.add(FIRST, TEXT);
            store.createCategory("Reading");
            category = category(store, "Reading");
            store.assignOrganization(FIRST, category, List.of("draft"));
            var old = store.getSearchEngine().snapshot();
            fail.set(true);
            rejects(IOException.class, () -> store.rename(FIRST, RENAMED));
            rejects(IOException.class, () -> store.delete(FIRST));
            check(store.getSearchEngine().snapshot() == old && Arrays.equals(Files.readAllBytes(root.resolve(FIRST)), TEXT)
                    && !Files.exists(root.resolve(RENAMED)), "Post-move I/O failure rolls back rename and organized deletion");
            Path stage = root.resolve(".iit-store/organization-next");
            Files.createDirectory(stage);
            rejects(IOException.class, () -> store.renameCategory(category, "Rejected"));
            check(store.getSearchEngine().snapshot() == old, "Unsafe stage blocks metadata write without publication");
            Files.delete(stage);
        }
        byte[] valid = Files.readAllBytes(manifest);
        byte[] unknown = valid.clone();
        unknown[7]++;
        for (byte[] invalid : List.of(unknown, Arrays.copyOf(valid, valid.length - 2))) {
            Files.write(manifest, invalid);
            var before = fileDigests(root);
            rejects(IOException.class, () -> new DocumentStore(root).close());
            check(fileDigests(root).equals(before), "Invalid manifest, originals and bookkeeping remain untouched after failed reopen");
        }
        Files.write(manifest, valid);
        DocumentOrganization organization;
        try (var store = new DocumentStore(root)) {
            organization = org(store);
            check(organization.entry(FIRST).category().equals(category), "Restored manifest opens and lock is released");
        }
        var journal = new OrganizationManifest.State(organization,
                new OrganizationManifest.Relocation(FIRST, RENAMED, ManagedBijoyMetadata.fingerprint(TEXT)));
        installManifest(manifest, OrganizationManifest.encode(journal));
        try (var store = new DocumentStore(root)) {
            check(org(store).entry(FIRST).tags().equals(List.of("draft")), "Interrupted pre-move journal recovers old filename");
        }
        installManifest(manifest, OrganizationManifest.encode(journal));
        Files.move(root.resolve(FIRST), root.resolve(RENAMED), StandardCopyOption.ATOMIC_MOVE);
        Files.write(root.resolve(RENAMED), utf8("changed"));
        rejects(IOException.class, () -> new DocumentStore(root).close());
        Files.write(root.resolve(RENAMED), TEXT);
        try (var store = new DocumentStore(root)) {
            check(org(store).entry(RENAMED).tags().equals(List.of("draft")), "Mismatched recovery fails closed and accepts restored original");
        }
    }

    private static void retrievalLimits(Path root) throws Exception {
        try (var store = new DocumentStore(root)) {
            StringBuilder broad = new StringBuilder();
            for (int i = 0; i < 65; i++) { broad.append("broad").append(i).append(' '); }
            store.add("broad.txt", utf8(broad.toString()));
            store.createCategory("Empty");
            String empty = category(store, "Empty");
            rejects(IllegalArgumentException.class, () -> store.getSearchEngine().searchClassical(
                    "broad", ClassicalRetrieval.Mode.PREFIX, 1, empty));
            rejects(IllegalArgumentException.class, () -> store.getSearchEngine().searchBoolean("harbor AND", empty));
            check(true, "Empty category cannot bypass expansion or query validation");
        }
        var bounded = DocumentOrganization.EMPTY;
        for (int i = 1; i < DocumentOrganization.MAX_CATEGORIES; i++) { bounded = bounded.createCategory("Category " + i); }
        var full = bounded;
        rejects(IllegalArgumentException.class, () -> full.createCategory("Excess"));
    }

    private static void bijoy(Path root) throws Exception {
        byte[] doc = DocxTextExtractorTests.bijoyManagedFixture("Avwg eB cwo|");
        var discovery = DocxBijoySelection.discover(doc);
        var selection = new DocxBijoySelection.Selection(discovery.binding(), DocxBijoySelection.CONVERTER_VERSION, List.of(0));
        try (var store = DocumentStore.openMixed(root)) { store.addBijoyDocx("legacy.docx", doc, selection); }
        try (var store = DocumentStore.openMixed(root)) {
            check(org(store).entry("legacy.docx").equals(DocumentOrganization.UNASSIGNED)
                    && store.getSearchEngine().searchPhrase("আমি বই").size() == 1, "Older mixed store with Bijoy metadata opens unchanged");
            store.assignOrganization("legacy.docx", DocumentOrganization.DEFAULT, List.of("বাংলা"));
            store.rename("legacy.docx", "renamed.docx");
        }
        try (var store = DocumentStore.openMixed(root)) {
            check(store.getSearchEngine().searchPhrase("আমি বই").getFirst().getFilename().equals("renamed.docx")
                    && Arrays.equals(doc, store.getSearchEngine().getIndexedDocumentBytes("renamed.docx"))
                    && org(store).entry("renamed.docx").tags().equals(List.of("বাংলা")), "Renamed Bijoy selection settles across restart");
            store.delete("renamed.docx");
        }
        try (var store = DocumentStore.openMixed(root)) {
            check(store.listDocumentNames().isEmpty() && org(store).entries().isEmpty(), "Organized Bijoy deletion releases both metadata references");
        }
    }

    private static void realOcr(Path root, Path fixture) throws Exception {
        byte[] bytes = Files.readAllBytes(fixture);
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        try (var service = OcrService.configured(System.getenv())) {
            if (service == null) { throw new IllegalArgumentException("Configure the real OCR service."); }
            DocumentOcr counted = (format, original) -> {
                calls.incrementAndGet();
                return service.extract(format, original);
            };
            Files.createDirectory(root);
            Files.write(root.resolve("old.png"), bytes);
            String category;
            try (var store = DocumentStore.openWithOcr(root, null, counted)) {
                var engine = store.getSearchEngine();
                check(calls.get() == 1 && engine.searchPhrase("বাংলা পাঠাগারের বিজ্ঞপ্তি", DocumentOrganization.DEFAULT).size() == 1
                        && engine.searchPhrase("Campus library notice", DocumentOrganization.DEFAULT).size() == 1,
                        "Existing bilingual PNG starts Uncategorized with real OCR text");
                store.createCategory("Library");
                category = category(store, "Library");
                long start = System.nanoTime();
                store.assignOrganization("old.png", category, List.of("বাংলা"));
                long assigned = System.nanoTime();
                store.rename("old.png", "library.png");
                long renamed = System.nanoTime();
                check(calls.get() == 1 && Arrays.equals(bytes, engine.getIndexedDocumentBytes("library.png"))
                        && engine.searchPhrase("বাংলা পাঠাগারের বিজ্ঞপ্তি", category).getFirst().getFilename().equals("library.png")
                        && engine.findIndexedContent("library.png").source() == ExtractedDocument.Source.OCR,
                        "Metadata edit and rename reuse real OCR content and original bytes");
                for (int i = 0; i < 1000; i++) { engine.searchTopK("বাংলা library", 1, category); }
                long searchStart = System.nanoTime();
                for (int i = 0; i < 10_000; i++) { engine.searchTopK("বাংলা library", 1, category); }
                long searchEnd = System.nanoTime();
                System.out.printf(java.util.Locale.ROOT, "Real OCR fixture bytes=%d; assign=%.3f ms; rename=%.3f ms; "
                                + "filtered Top 1 mean=%.3f us (10,000 warmed calls)%n", bytes.length,
                        (assigned - start) / 1e6, (renamed - assigned) / 1e6, (searchEnd - searchStart) / 1e7);
            }
            try (var store = DocumentStore.openWithOcr(root, null, counted)) {
                check(calls.get() == 2 && org(store).entry("library.png").tags().equals(List.of("বাংলা"))
                        && store.getSearchEngine().searchPhrase("বাংলা পাঠাগারের বিজ্ঞপ্তি", category).size() == 1,
                        "Restart reruns real OCR once and retains organization and retrieval");
            }
        }
    }

    private static DocumentOrganization org(DocumentStore store) throws IOException { return store.organizationInventory().organization(); }
    private static String category(DocumentStore store, String label) throws IOException {
        return org(store).categories().entrySet().stream().filter(entry -> entry.getValue().equals(label))
                .map(Map.Entry::getKey).findFirst().orElseThrow();
    }
    private static byte[] utf8(String text) { return text.getBytes(StandardCharsets.UTF_8); }
    private static void check(boolean ok, String label) {
        if (!ok) { throw new AssertionError(label); }
        passed++;
        System.out.println("PASS: " + label);
    }
    private static void rejects(Class<? extends Exception> expected, Action operation) throws Exception {
        try { operation.run(); }
        catch (Exception failure) {
            if (!expected.isInstance(failure)) { throw failure; }
            return;
        }
        throw new AssertionError("Expected " + expected.getSimpleName());
    }
    @FunctionalInterface private interface Action { void run() throws Exception; }
}
