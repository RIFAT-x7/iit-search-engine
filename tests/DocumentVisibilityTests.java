import com.sun.management.ThreadMXBean;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;

public final class DocumentVisibilityTests {
    private static final DocumentOrganization.Visibility PUBLIC = DocumentOrganization.Visibility.READER_VISIBLE;
    private static final DocumentOrganization.Visibility PRIVATE = DocumentOrganization.Visibility.ADMIN_ONLY;
    private static int passed;

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("iit-visibility");
        try {
            if (List.of(args).equals(List.of("real-ocr"))) {
                realOcr(root);
                System.out.println("Visibility real OCR: total passed: " + passed + "; total failed: 0");
                return;
            }
            migration(root);
            failures(root);
            independentProtection(root);
            isolation(root);
            canonicalReuse(root);
            benchmark(root);
            System.out.println("Document visibility: total passed: " + passed + "; total failed: 0");
        } finally {
            try (var contents = Files.walk(root)) {
                for (Path file : contents.sorted(Comparator.reverseOrder()).toList()) { Files.delete(file); }
            }
        }
    }

    private static void independentProtection(Path parent) throws Exception {
        Path collection = Files.createDirectory(parent.resolve("durable-protection"));
        Files.writeString(collection.resolve("notice.txt"), "disposable authorization record");
        try (var store = open(collection)) { store.enableVisibility(); }
        Path witness = collection.resolve(OrganizationManifest.COLLECTION_PROTECTION);
        check(Files.isRegularFile(witness), "migration writes a root witness outside private metadata");

        // Model opening a valid Phase 9E.5 backup that predates the independent witness.
        Files.delete(witness);
        rejects(IOException.class, () -> { try (var unused = new DocumentStore(collection)) {} },
                "an intact Phase 9E.5 backup still refuses legacy open");
        try (var store = open(collection)) {
            check(Files.isRegularFile(witness) && store.getSearchEngine().snapshot().reader().find("notice.txt") != null,
                    "authenticated startup adds the witness to a verified Phase 9E.5 store");
        }
        Path metadata = collection.resolve(".iit-store");
        Path retained = Files.move(metadata, parent.resolve("retained-protection-metadata"));
        rejects(IOException.class, () -> { try (var unused = new DocumentStore(collection)) {} },
                "lost private directory does not convert protected originals into a legacy collection");
        rejects(IOException.class, () -> { try (var unused = open(collection)) {} },
                "authenticated setup also fails closed when the witnessed directory is missing");
        rejects(IOException.class, () -> new SearchEngine().buildIndex(collection.toString()),
                "unmanaged scanning refuses the witnessed collection without its directory");
        check(Files.notExists(metadata) && Files.readString(collection.resolve("notice.txt")).equals("disposable authorization record"),
                "refusal does not create replacement metadata or change originals");
        Files.move(retained, metadata);
        Files.write(witness, new byte[]{0});
        rejects(IOException.class, () -> { try (var unused = open(collection)) {} }, "damaged witness fails closed");
        Files.write(witness, OrganizationManifest.VISIBILITY_MARKER);
        try (var store = open(collection)) {
            check(store.getSearchEngine().snapshot().reader().find("notice.txt") != null,
                    "verified matching files restore the protected view");
        }
    }

    private static void migration(Path parent) throws Exception {
        Path root = Files.createDirectory(parent.resolve("migration"));
        Files.writeString(root.resolve("public.txt"), "campus library");
        Path backup = Files.createDirectory(parent.resolve("pre-migration-backup"));
        try (var legacy = new DocumentStore(root)) {
            legacy.createCategory("Campus");
            legacy.assignOrganization("public.txt", category(legacy.getSearchEngine().snapshot(), "Campus"), List.of("Bilingual"));
        }
        try (var files = Files.walk(root)) {
            for (Path file : files.sorted().toList()) {
                if (!file.equals(root)) { Files.copy(file, backup.resolve(root.relativize(file))); }
            }
        }
        try (var store = open(root)) {
            var engine = store.getSearchEngine();
            check(engine.snapshot().reader() == null, "legacy collection has no reader retrieval view");
            var original = engine.snapshot().find("public.txt");
            store.enableVisibility();
            var migrated = engine.snapshot();
            check(migrated.organization().visibility("public.txt") == PUBLIC, "explicit migration grants existing document");
            check(migrated.reader().names().equals(java.util.Set.of("public.txt")), "reader view is published with migration");
            check(migrated.reader().find("public.txt").sharesPayload(original), "reader view shares canonical payload");
            check(migrated.organization().entry("public.txt").tags().equals(List.of("Bilingual")), "migration retains original tags");
            rejects(IllegalArgumentException.class, store::enableVisibility, "migration cannot republish later uploads");
            store.add("private.txt", "private campus memo".getBytes(UTF_8));
            check(engine.snapshot().reader() == migrated.reader(), "hidden upload reuses the existing reader view");
            check(engine.snapshot().organization().visibility("private.txt") == PRIVATE, "new upload defaults private");
            store.replace("private.txt", "new private memo".getBytes(UTF_8));
            store.rename("private.txt", "private-renamed.txt");
            check(engine.snapshot().reader() == migrated.reader(), "hidden replacement and rename do not touch reader state");
            store.replace("public.txt", "renovated library".getBytes(UTF_8));
            store.rename("public.txt", "published.txt");
            check(engine.snapshot().reader().find("public.txt") == null
                    && engine.snapshot().reader().find("published.txt").extractedText().equals("renovated library"),
                    "reader grant relocates and replacement uses new text");
            check(migrated.reader().find("public.txt").extractedText().equals("campus library"), "previous immutable view is coherent");
        }
        rejects(IOException.class, () -> { try (var unused = new DocumentStore(root)) {} }, "legacy managed HTTP mode cannot open");
        rejects(IOException.class, () -> new SearchEngine().buildIndex(root.toString()), "unmanaged scanning cannot open");
        try (var store = open(root)) {
            var reader = store.getSearchEngine().snapshot().reader();
            check(reader.find("published.txt") != null && reader.find("private-renamed.txt") == null, "restart preserves visibility");
            store.setVisibility("private-renamed.txt", PUBLIC);
            check(store.getSearchEngine().snapshot().reader().find("private-renamed.txt") != null, "explicit publication enables reader entry");
            store.setVisibility("private-renamed.txt", PRIVATE);
            check(store.getSearchEngine().snapshot().reader().find("private-renamed.txt") == null, "explicit revocation removes reader entry");
            store.delete("published.txt");
            store.add("published.txt", "replacement filename".getBytes(UTF_8));
        }
        try (var store = open(root)) {
            check(store.getSearchEngine().snapshot().reader().names().isEmpty(), "deleted grant cannot attach to reused name after restart");
        }
        try (var oldBackup = new DocumentStore(backup)) {
            var restored = oldBackup.getSearchEngine().snapshot();
            check(restored.reader() == null && restored.organization().entry("public.txt").tags().equals(List.of("Bilingual")),
                    "intact pre-migration backup preserves the legacy collection and organization metadata");
        }
    }

    private static void failures(Path parent) throws Exception {
        Path root = Files.createDirectory(parent.resolve("failures"));
        Files.writeString(root.resolve("document.txt"), "untouched original");
        try (var store = open(root)) { store.enableVisibility(); }
        Path work = root.resolve(".iit-store");
        Path manifest = work.resolve(OrganizationManifest.FILE);
        Path guard = work.resolve(OrganizationManifest.VISIBILITY_REQUIRED);
        Path integrity = work.resolve(OrganizationManifest.INITIALIZED);
        byte[] saved = Files.readAllBytes(manifest);
        byte[] digest = Files.readAllBytes(integrity);
        Files.delete(manifest);
        rejects(IOException.class, () -> { try (var unused = open(root)) {} }, "missing initialized manifest fails closed");
        Files.write(manifest, saved);
        Files.delete(guard);
        rejects(IOException.class, () -> { try (var unused = open(root)) {} }, "manifest without protection marker fails closed");
        rejects(IOException.class, () -> new SearchEngine().buildIndex(root.toString()), "manifest header blocks insecure fallback without marker");
        Files.write(guard, OrganizationManifest.VISIBILITY_MARKER);
        Files.write(manifest, Arrays.copyOf(saved, saved.length - 1));
        rejects(IOException.class, () -> { try (var unused = open(root)) {} }, "truncated visibility manifest fails closed");
        byte[] bogus = OrganizationManifest.encode(new OrganizationManifest.State(
                DocumentOrganization.EMPTY.enableVisibility(java.util.Set.of("missing.txt")), null));
        Files.write(manifest, bogus);
        Files.write(integrity, new OrganizationManifest.Integrity(ManagedBijoyMetadata.fingerprint(bogus), null).encode());
        rejects(IOException.class, () -> { try (var unused = open(root)) {} }, "matching digest cannot grant a missing document");
        Files.write(manifest, OrganizationManifest.encode(OrganizationManifest.EMPTY));
        Files.write(integrity, new OrganizationManifest.Integrity(ManagedBijoyMetadata.fingerprint(Files.readAllBytes(manifest)), null).encode());
        rejects(IOException.class, () -> { try (var unused = open(root)) {} }, "visibility marker blocks a consistent legacy manifest downgrade");
        Files.write(manifest, saved);
        Files.write(integrity, digest);
        try (var store = open(root)) {
            check(store.getSearchEngine().snapshot().reader().find("document.txt") != null, "verified matching protected backup opens");
        }
        byte[] revoked = OrganizationManifest.encode(new OrganizationManifest.State(
                DocumentOrganization.EMPTY.enableVisibility(java.util.Set.of()), null));
        Path staged = work.resolve(OrganizationManifest.STAGED);
        Files.write(staged, revoked);
        Files.write(integrity, new OrganizationManifest.Integrity(
                ManagedBijoyMetadata.fingerprint(saved), ManagedBijoyMetadata.fingerprint(revoked)).encode());
        try (var store = open(root)) {
            check(store.getSearchEngine().snapshot().reader().find("document.txt") != null,
                    "staged visibility revocation preserves the committed view before the atomic move");
        }
        Files.move(staged, manifest, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        try (var store = open(root)) {
            check(store.getSearchEngine().snapshot().reader().find("document.txt") == null,
                    "committed visibility revocation takes effect on restart before journal settlement");
        }

        Path interrupted = Files.createDirectory(parent.resolve("interrupted"));
        Files.writeString(interrupted.resolve("document.txt"), "untouched original");
        var hook = new DocumentStore.AfterMove() {
            @Override public void verify() {}
            @Override public void beforeVisibilityCommit() throws IOException { throw new IOException("Injected interruption"); }
        };
        try (var store = DocumentStore.openAuthenticated(interrupted, false, null, null, hook)) {
            rejects(IOException.class, store::enableVisibility, "interrupted publication is reported");
            check(store.getSearchEngine().snapshot().reader() == null, "interrupted migration never publishes reader access");
            rejects(IOException.class, store::organizationInventory, "interrupted migration closes current collection operations");
        }
        rejects(IOException.class, () -> { try (var unused = new DocumentStore(interrupted)) {} }, "interrupted migration blocks legacy startup");
        rejects(IOException.class, () -> { try (var unused = open(interrupted)) {} }, "interrupted migration requires verified backup");
        check(Files.readString(interrupted.resolve("document.txt")).equals("untouched original"), "failure leaves original bytes untouched");
    }

    private static void isolation(Path parent) throws Exception {
        Path root = Files.createDirectory(parent.resolve("isolated"));
        Files.writeString(root.resolve("one.txt"), "campus library পাঠাগার campus academic");
        Files.writeString(root.resolve("two.txt"), "campus archive campus library");
        try (var store = open(root)) {
            var engine = store.getSearchEngine();
            store.createCategory("Shared");
            String shared = category(engine.snapshot(), "Shared");
            store.assignOrganization("one.txt", shared, List.of());
            store.enableVisibility();
            String baseline = queries(engine.snapshot().reader(), shared);
            var view = engine.snapshot().reader();

            StringBuilder hidden = new StringBuilder("campus campus library highlyrestricted ");
            for (int i = 0; i < 80; i++) { hidden.append("campus").append(letters(i)).append(' '); }
            store.add("hidden.txt", hidden.toString().getBytes(UTF_8));
            store.createCategory("Private category");
            store.assignOrganization("hidden.txt", category(engine.snapshot(), "Private category"), List.of("Secret tag"));
            check(queries(engine.snapshot().reader(), shared).equals(baseline),
                    "private corpus leaves keyword scores, Top-K, positional modes and classical results bit-identical");
            check(engine.snapshot().reader() == view, "hidden changes preserve reader snapshot identity");
            check(OrganizationHttp.readerCategories(view).equals(OrganizationHttp.readerCategories(engine.snapshot().reader()))
                    && !OrganizationHttp.readerCategories(view).contains("Private"), "category choices and counts are isolated");
            check(view.find("hidden.txt") == null && view.find("one.txt").extractedText().equals("campus library পাঠাগার campus academic"),
                    "direct content and snippet source come from reader view only");
            rejects(IllegalArgumentException.class, () -> engine.searchClassical("campus", ClassicalRetrieval.Mode.PREFIX, 1),
                    "private vocabulary crosses the administrator expansion limit");

            // Long non-matching words charge the substring work budget before testing containment.
            StringBuilder noise = new StringBuilder();
            for (int i = 0; i < 2800; i++) { noise.append("x".repeat(61)).append(letters(i)).append(' '); }
            store.add("hidden-noise.txt", noise.toString().getBytes(UTF_8));
            String expensive = "z".repeat(64);
            rejects(IllegalArgumentException.class, () -> engine.searchClassical(expensive, ClassicalRetrieval.Mode.SUBSTRING, null),
                    "private vocabulary crosses the administrator work limit");
            var unaffected = SearchEngine.captured(engine.snapshot().reader())
                    .searchClassical(expensive, ClassicalRetrieval.Mode.SUBSTRING, null);
            check(unaffected.equals(SearchEngine.captured(view).searchClassical(expensive, ClassicalRetrieval.Mode.SUBSTRING, null)),
                    "reader work-budget outcome and counters depend on readable terms only");
        }
    }

    private static String queries(SearchEngine.EngineState state, String category) {
        SearchEngine reader = SearchEngine.captured(state);
        var signature = new StringBuilder();
        for (String filter : new String[]{null, category}) {
            for (var list : List.of(reader.search("campus library", filter), reader.searchTopK("campus library", 1, filter))) {
                for (var match : list) {
                    signature.append(match.getDocument().getFilename()).append(':')
                            .append(Double.doubleToLongBits(match.getScore())).append(';');
                }
            }
            signature.append(reader.searchPhrase("campus library", filter))
                    .append(reader.searchBoolean("campus AND library", filter));
            signature.append(reader.searchClassical("campuz", ClassicalRetrieval.Mode.FUZZY, 1, filter))
                    .append(reader.searchClassical("cam", ClassicalRetrieval.Mode.PREFIX, 1, filter))
                    .append(reader.searchClassical("amp", ClassicalRetrieval.Mode.SUBSTRING, 1, filter));
        }
        return signature.toString();
    }

    private static void canonicalReuse(Path parent) throws Exception {
        Path mixed = Files.createDirectory(parent.resolve("mixed"));
        var image = new java.awt.image.BufferedImage(32, 32, java.awt.image.BufferedImage.TYPE_BYTE_GRAY);
        javax.imageio.ImageIO.write(image, "png", mixed.resolve("scan.png").toFile());
        var calls = new AtomicInteger();
        DocumentOcr ocr = (format, bytes) -> {
            calls.incrementAndGet();
            return new ExtractedDocument("indexed পাঠাগার", ExtractedDocument.Source.OCR);
        };
        try (var store = DocumentStore.openAuthenticated(mixed, true, null, ocr)) {
            store.enableVisibility();
            check(store.getSearchEngine().snapshot().reader().find("scan.png").extractedText().equals("indexed পাঠাগার"),
                    "reader indexes shared canonical OCR output");
            store.setVisibility("scan.png", PRIVATE);
            store.setVisibility("scan.png", PUBLIC);
            store.rename("scan.png", "renamed.png");
            check(calls.get() == 1, "visibility changes and rename do not repeat extraction");
            byte[] original = DocxTextExtractorTests.bijoyManagedFixture("Avwg eB cwo|");
            try (var review = new BijoyAdminSession(store, null)) {
                var session = review.discover("bijoy.docx", false, new java.io.ByteArrayInputStream(original));
                check(!session.groups().isEmpty(), "real DOCX review finds Bijoy groups");
                review.commit(session.id(), List.of(0));
            }
            var after = store.getSearchEngine().snapshot();
            check(after.reader().find("bijoy.docx") == null && after.find("bijoy.docx").extractedText().contains("আমি"),
                    "real Bijoy upload commits canonical text as administrator-only");
            store.setVisibility("bijoy.docx", PUBLIC);
            check(store.getSearchEngine().snapshot().reader().find("bijoy.docx").sharesPayload(after.find("bijoy.docx")),
                    "publication reuses the converted canonical text and original bytes");
        }
    }

    private static void realOcr(Path root) throws Exception {
        Path corpus = Files.createDirectory(root.resolve("corpus"));
        Path stock = root.resolve("synthetic");
        OcrEvaluation.main(new String[]{"fixtures", stock.toString()});
        try (var ocr = OcrService.configured(System.getenv())) {
            if (ocr == null) { throw new IOException("The real OCR check requires the existing verified OCR configuration."); }
            ocr.probe();
            try (var store = DocumentStore.openAuthenticated(corpus, true, null, ocr)) {
                store.enableVisibility();
                byte[] image = Files.readAllBytes(stock.resolve("bilingual.png"));
                byte[] pdf = Files.readAllBytes(stock.resolve("mixed-pages.pdf"));
                store.add("bilingual.png", image);
                store.add("mixed.pdf", pdf);
                var complete = store.getSearchEngine().snapshot();
                check(complete.reader().names().isEmpty(), "real OCR uploads start private");
                check(complete.find("bilingual.png").source() == ExtractedDocument.Source.OCR
                        && complete.find("mixed.pdf").source() == ExtractedDocument.Source.MIXED,
                        "real Tesseract and mixed PDF extraction are retained");
                store.setVisibility("bilingual.png", PUBLIC);
                store.setVisibility("mixed.pdf", PUBLIC);
                var reader = store.getSearchEngine().snapshot().reader();
                check(SearchEngine.captured(reader).searchPhrase("বাংলা পাঠাগারের বিজ্ঞপ্তি").size() == 2,
                        "reader retrieves both published Bengali OCR phrases");
                check(Arrays.equals(image, reader.find("bilingual.png").copyOriginalBytes())
                        && Arrays.equals(pdf, reader.find("mixed.pdf").copyOriginalBytes()), "real OCR publication preserves original bytes");
                check(reader.find("mixed.pdf").sharesPayload(complete.find("mixed.pdf")), "reader view reuses mixed canonical output");
                store.setVisibility("mixed.pdf", PRIVATE);
                check(SearchEngine.captured(store.getSearchEngine().snapshot().reader())
                        .searchPhrase("বাংলা পাঠাগারের বিজ্ঞপ্তি").size() == 1, "reader cannot find revoked OCR text");
            }
        }
    }

    private static void benchmark(Path parent) throws Exception {
        Path root = Files.createDirectory(parent.resolve("benchmark"));
        for (int document = 0; document < 96; document++) {
            var text = new StringBuilder();
            for (int token = 0; token < 160; token++) {
                text.append("campus ").append("word").append(letters(document * 160 + token)).append(' ');
            }
            Files.writeString(root.resolve("sample-" + document + ".txt"), text);
        }
        try (var store = open(root)) {
            var engine = store.getSearchEngine();
            var current = engine.snapshot();
            var both = current.withOrganization(current.organization().enableVisibility(current.names()));
            for (int i = 0; i < 3; i++) { engine.withReaderView(both); }
            ThreadMXBean bean = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
            boolean allocation = bean != null && bean.isThreadAllocatedMemorySupported() && bean.isThreadAllocatedMemoryEnabled();
            long[] nanos = new long[7], allocated = new long[7];
            for (int i = 0; i < nanos.length; i++) {
                long before = allocation ? bean.getCurrentThreadAllocatedBytes() : 0;
                long start = System.nanoTime();
                var reader = engine.withReaderView(both).reader();
                nanos[i] = System.nanoTime() - start;
                allocated[i] = allocation ? bean.getCurrentThreadAllocatedBytes() - before : -1;
                if (reader.names().size() != 96) { throw new AssertionError("Incomplete benchmark view"); }
            }
            Arrays.sort(nanos);
            Arrays.sort(allocated);
            var heap = ManagementFactory.getMemoryMXBean();
            System.gc();
            long usedBefore = heap.getHeapMemoryUsage().getUsed();
            var retained = new java.util.ArrayList<SearchEngine.EngineState>();
            for (int i = 0; i < 5; i++) { retained.add(engine.withReaderView(both).reader()); }
            System.gc();
            long estimatedRetained = (heap.getHeapMemoryUsage().getUsed() - usedBefore) / retained.size();
            java.lang.ref.Reference.reachabilityFence(retained);
            long start = System.nanoTime();
            store.enableVisibility();
            double migration = (System.nanoTime() - start) / 1e6;
            start = System.nanoTime();
            store.setVisibility("sample-0.txt", PRIVATE);
            double update = (System.nanoTime() - start) / 1e6;
            System.out.printf(Locale.ROOT, "Visibility benchmark (96 docs, 30720 tokens): reader build median %.2f ms, "
                    + "median allocated bytes %d, estimated retained bytes %d, migration %.2f ms, single revoke %.2f ms%n",
                    nanos[3] / 1e6, allocated[3], estimatedRetained, migration, update);
        }
    }

    private static String letters(int index) {
        return new String(new char[]{(char) ('a' + index / 676 % 26), (char) ('a' + index / 26 % 26),
                (char) ('a' + index % 26)});
    }

    private static String category(SearchEngine.EngineState view, String label) {
        return view.organization().categories().entrySet().stream().filter(entry -> label.equals(entry.getValue()))
                .findFirst().orElseThrow().getKey();
    }

    private static DocumentStore open(Path path) throws IOException {
        return DocumentStore.openAuthenticated(path, false, null, null);
    }

    private static void check(boolean result, String name) {
        if (!result) { throw new AssertionError(name); }
        passed++;
    }

    private static void rejects(Class<? extends Exception> type, Checked operation, String name) throws Exception {
        try {
            operation.run();
            throw new AssertionError(name + " unexpectedly succeeded");
        } catch (Exception failure) {
            if (!type.isInstance(failure)) { throw failure; }
            passed++;
        }
    }

    @FunctionalInterface private interface Checked { void run() throws Exception; }
}
