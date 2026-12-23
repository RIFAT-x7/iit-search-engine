import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

final class MixedManagedDocumentTests {
    private static final String COMMON = "alpha and beta alpha";
    private static int passed;
    private static int failed;
    private static int skipped;

    @FunctionalInterface
    private interface Check { void run() throws Exception; }

    public static void main(String[] args) throws Exception {
        run("Mixed initial load owns exact names, original bytes and canonical text", MixedManagedDocumentTests::initial);
        run("Mixed ranking, ties, positions, Boolean precedence and Top-K", MixedManagedDocumentTests::retrieval);
        run("Mixed add, same-format replace, delete, reopen and empty rebuild", MixedManagedDocumentTests::mutations);
        run("Mixed reload reconciles offline changes and preserves the prior state on failure", MixedManagedDocumentTests::reload);
        run("Binary profiles and mismatched input fail before changing visible originals", MixedManagedDocumentTests::invalidContent);
        run("Per-document caps and caller-owned streams apply to mixed input", MixedManagedDocumentTests::documentLimit);
        run("Binary streams stop at the extractor cap plus one", MixedManagedDocumentTests::binaryStreamLimit);
        run("Oversized stored originals fail open and reload before publication", MixedManagedDocumentTests::storedLimits);
        run("Completing a candidate prevents further writes", MixedManagedDocumentTests::completedCandidate);
        run("Document count limit is inclusive and mixed-only", MixedManagedDocumentTests::countLimit);
        run("Aggregate original byte limit is inclusive", MixedManagedDocumentTests::originalLimit);
        run("Aggregate canonical UTF-16 limit is inclusive", MixedManagedDocumentTests::textLimit);
        run("Aggregate position limit includes stop words", MixedManagedDocumentTests::positionLimit);
        run("Mixed admission rejects unsafe, reserved, colliding and legacy DOC names", MixedManagedDocumentTests::names);
        run("Managed TXT and standalone TXT entry points stay isolated", MixedManagedDocumentTests::isolation);
        run("Unexpected post-move originals are preserved and reload repairs the generation", MixedManagedDocumentTests::interference);
        links();
        System.out.printf("Mixed managed documents: total passed: %d; total failed: %d; total skipped: %d%n",
                passed, failed, skipped);
        if (failed != 0) { System.exit(1); }
    }

    private static void initial() throws Exception {
        try (Fixture f = new Fixture()) {
            byte[] pdf = PdfTextExtractorTests.pdf(COMMON);
            byte[] docx = DocxTextExtractorTests.documentWithText("alpha বাংলা beta");
            byte[] txt = utf8("\uFEFF" + COMMON + "\r\n");
            f.write("B.PdF", pdf);
            f.write("a.TxT", txt);
            f.write("বাংলা.DoCx", docx);
            long start = System.nanoTime();
            try (DocumentStore store = DocumentStore.openMixed(f.root)) {
                long milliseconds = (System.nanoTime() - start) / 1_000_000;
                System.out.printf("Mixed open observation: 3 documents, %d original bytes, %d ms%n",
                        pdf.length + docx.length + txt.length, milliseconds);
                check(store.listDocumentNames().equals(List.of("B.PdF", "a.TxT", "বাংলা.DoCx")), "Natural name order");
                SearchEngine engine = store.getSearchEngine();
                verify(engine, "B.PdF", 1, DocumentFormat.PDF, "application/pdf", COMMON, pdf);
                verify(engine, "a.TxT", 2, DocumentFormat.TXT, "text/plain; charset=utf-8", "\uFEFF" + COMMON + "\r\n", txt);
                verify(engine, "বাংলা.DoCx", 3, DocumentFormat.DOCX,
                        "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "alpha বাংলা beta", docx);
                check(engine.findIndexedContent("B.pdf") == null && engine.findIndexedContent(null) == null, "Exact/null lookup");
                List<SearchResult> bangla = engine.search("বাংলা");
                check(bangla.size() == 1 && bangla.get(0).getDocument().getFilename().equals("বাংলা.DoCx"),
                        "Extracted Bangla is searchable in the mixed collection");
            }
        }
    }

    private static void retrieval() throws Exception {
        try (Fixture f = new Fixture()) {
            f.write("a.txt", utf8(COMMON));
            f.write("b.pdf", PdfTextExtractorTests.pdf(COMMON));
            f.write("c.docx", DocxTextExtractorTests.documentWithText(COMMON));
            f.write("x.txt", utf8("beta omega"));
            f.write("y.txt", utf8("sigma"));
            try (DocumentStore store = DocumentStore.openMixed(f.root)) {
                SearchEngine engine = store.getSearchEngine();
                var full = engine.search("alpha beta alpha");
                check(full.stream().map(r -> r.getDocument().getFilename()).toList()
                        .equals(List.of("a.txt", "b.pdf", "c.docx", "x.txt")), "Ranking or tie order");
                double alpha = Math.log(6.0 / 4.0) + 1.0;
                double beta = Math.log(6.0 / 5.0) + 1.0;
                for (int i = 0; i < full.size(); i++) {
                    double expected = i < 3 ? 2 * alpha + beta : beta;
                    check(bits(full.get(i).getScore()) == bits(expected), "Independent TF-IDF expectation");
                }
                for (int k : new int[] {1, 2, 3, 4, 5, Integer.MAX_VALUE}) {
                    var prefix = full.subList(0, Math.min(k, full.size()));
                    var top = engine.searchTopK("alpha beta alpha", k);
                    check(top.size() == prefix.size(), "Top-K size");
                    for (int i = 0; i < top.size(); i++) {
                        check(top.get(i).getDocument() == prefix.get(i).getDocument()
                                && bits(top.get(i).getScore()) == bits(prefix.get(i).getScore()), "Top-K prefix");
                    }
                }
                var trio = List.of("a.txt", "b.pdf", "c.docx");
                check(names(engine.searchPhrase("alpha and beta")).equals(trio), "Stop-word phrase positions");
                check(engine.searchPhrase("omega sigma").isEmpty(), "Phrase crossed documents");
                check(names(engine.searchBoolean("sigma OR alpha AND beta"))
                        .equals(List.of("a.txt", "b.pdf", "c.docx", "y.txt")), "AND precedence");
            }
        }
    }

    private static void mutations() throws Exception {
        try (Fixture f = new Fixture()) {
            byte[] before = PdfTextExtractorTests.pdf(COMMON);
            byte[] after = PdfTextExtractorTests.pdf("fresh term");
            try (DocumentStore store = DocumentStore.openMixed(f.root)) {
                store.add("record.v1.PDF", before);
                before[0] = 0;
                SearchEngine engine = store.getSearchEngine();
                IndexedContent old = engine.findIndexedContent("record.v1.PDF");
                check(old.copyOriginalBytes()[0] == '%', "Caller array leaked into stored bytes");
                store.add("a.docx", DocxTextExtractorTests.documentWithText("other"));
                expect(NoSuchFileException.class, () -> store.replace("record.v1.pdf", after));
                expect(NoSuchFileException.class, () -> store.replace("record.v1.docx",
                        DocxTextExtractorTests.documentWithText("fresh term")));
                store.replace("record.v1.PDF", after);
                check(old.extractedText().equals(COMMON), "Old generation changed");
                verify(engine, "record.v1.PDF", 2, DocumentFormat.PDF, "application/pdf", "fresh term", after);
                check(engine.search("alpha").isEmpty(), "Old terms survived replacement");
                store.delete("a.docx");
            }
            try (DocumentStore store = DocumentStore.openMixed(f.root)) {
                verify(store.getSearchEngine(), "record.v1.PDF", 1, DocumentFormat.PDF, "application/pdf", "fresh term", after);
                store.delete("record.v1.PDF");
                check(store.listDocumentNames().isEmpty() && store.getSearchEngine().search("fresh").isEmpty(),
                        "Last deletion retained state");
            }
            try (DocumentStore store = DocumentStore.openMixed(f.root)) {
                check(store.listDocumentNames().isEmpty(), "Deletion did not survive restart");
            }
        }
    }

    private static void reload() throws Exception {
        try (Fixture f = new Fixture(); DocumentStore store = DocumentStore.openMixed(f.root)) {
            byte[] original = DocxTextExtractorTests.documentWithText(COMMON);
            store.add("one.docx", original);
            SearchEngine engine = store.getSearchEngine();
            IndexedContent old = engine.findIndexedContent("one.docx");
            f.write("one.docx", utf8("invalid"));
            expect(IOException.class, () -> store.delete("one.docx"));
            expect(DocumentExtractionException.class, store::reload);
            check(engine.findIndexedContent("one.docx") == old && store.listDocumentNames().equals(List.of("one.docx")),
                    "Failed reload changed generation");
            f.write("one.docx", DocxTextExtractorTests.documentWithText("updated"));
            f.write("two.pdf", PdfTextExtractorTests.pdf("other"));
            store.reload();
            check(names(engine.searchBoolean("updated OR other")).equals(List.of("one.docx", "two.pdf")), "Reload not published");
        }
    }

    private static void invalidContent() throws Exception {
        try (Fixture f = new Fixture(); DocumentStore store = DocumentStore.openMixed(f.root)) {
            byte[] pdf = PdfTextExtractorTests.pdf(COMMON);
            byte[] docx = DocxTextExtractorTests.documentWithText(COMMON);
            store.add("good.pdf", pdf);
            var engine = store.getSearchEngine();
            var before = engine.findIndexedContent("good.pdf");
            expect(DocumentExtractionException.class, () -> store.replace("good.pdf", docx));
            expect(DocumentExtractionException.class, () -> store.add("bad.docx", pdf));
            expect(IllegalArgumentException.class, () -> store.add("bad.txt", utf8("text\u0000")));
            var blank = expect(DocumentExtractionException.class, () -> store.add("blank.pdf", PdfTextExtractorTests.pdf((String) null)));
            check(blank.reason() == DocumentExtractionException.Reason.NO_MEANINGFUL_TEXT, "PDF profile escaped");
            var empty = expect(DocumentExtractionException.class,
                    () -> store.add("blank.docx", DocxTextExtractorTests.documentWithText(" ")));
            check(empty.reason() == DocumentExtractionException.Reason.DOCX_NO_MEANINGFUL_TEXT, "DOCX profile escaped");
            check(!Files.exists(f.root.resolve("bad.docx")) && !Files.exists(f.root.resolve("blank.pdf"))
                    && !Files.exists(f.root.resolve(".iit-store/previous")), "Failed admission touched disk or staging");
            check(Arrays.equals(pdf, Files.readAllBytes(f.root.resolve("good.pdf")))
                    && engine.findIndexedContent("good.pdf") == before, "Failed extraction changed original or state");
        }
    }

    private static void documentLimit() throws Exception {
        byte[] pdf = PdfTextExtractorTests.pdf(COMMON);
        try (Fixture f = new Fixture(); DocumentStore store = DocumentStore.openMixed(f.root, pdf.length)) {
            class CallerStream extends ByteArrayInputStream {
                boolean closed;
                CallerStream(byte[] bytes) { super(bytes); }
                @Override public void close() { closed = true; }
            }
            var exact = new CallerStream(pdf);
            store.add("exact.pdf", exact);
            check(!exact.closed, "Store closed successful input");
            var over = new CallerStream(Arrays.copyOf(pdf, pdf.length + 2));
            expect(IllegalArgumentException.class, () -> store.add("over.pdf", over));
            check(!over.closed && over.available() == 1, "Store consumed beyond cap+1 or closed rejected stream");
        }
        try (Fixture f = new Fixture(); DocumentStore store = DocumentStore.openMixed(f.root, DocxTextExtractor.MAX_INPUT + 1)) {
            byte[] over = new byte[1_048_577];
            check(expect(DocumentExtractionException.class, () -> store.add("over.pdf", over)).reason()
                    == DocumentExtractionException.Reason.INPUT_LIMIT, "PDF hard cap");
            check(expect(DocumentExtractionException.class, () -> store.add("over.docx", new byte[DocxTextExtractor.MAX_INPUT + 1])).reason()
                    == DocumentExtractionException.Reason.DOCX_INPUT_LIMIT, "DOCX hard cap");
        }
    }

    private static void binaryStreamLimit() throws Exception {
        try (Fixture f = new Fixture(); DocumentStore store = DocumentStore.openMixed(f.root, Integer.MAX_VALUE)) {
            for (String name : List.of("huge.pdf", "huge.docx")) {
                var stream = new CountingStream(64L * 1024 * 1024);
                var reason = name.endsWith(".pdf") ? DocumentExtractionException.Reason.INPUT_LIMIT
                        : DocumentExtractionException.Reason.DOCX_INPUT_LIMIT;
                var rejected = expect(DocumentExtractionException.class, () -> store.add(name, stream));
                check(rejected.reason() == reason && !rejected.getMessage().contains(name)
                        && rejected.getCause() == null, "Wrong or unsanitized extractor limit");
                int parserCap = name.endsWith(".pdf") ? PdfTextExtractor.MAX_INPUT_BYTES : DocxTextExtractor.MAX_INPUT;
                check(stream.consumed == parserCap + 1 && !stream.closed, "Binary stream read or closed past its bound");
                check(!Files.exists(f.root.resolve(name)), "Rejected binary became visible");
            }
        }
    }

    private static void storedLimits() throws Exception {
        try (Fixture f = new Fixture()) {
            f.write("a.txt", utf8("published"));
            for (String name : List.of("z.pdf", "z.docx")) {
                createSizedFile(f.root.resolve(name), name.endsWith(".pdf") ? PdfTextExtractor.MAX_INPUT_BYTES + 1 : DocxTextExtractor.MAX_INPUT + 1);
                var reason = name.endsWith(".pdf") ? DocumentExtractionException.Reason.INPUT_LIMIT
                        : DocumentExtractionException.Reason.DOCX_INPUT_LIMIT;
                var failure = expect(DocumentExtractionException.class,
                        () -> { try (var ignored = DocumentStore.openMixed(f.root, Integer.MAX_VALUE)) {} });
                check(failure.reason() == reason && !Files.exists(f.root.resolve(".iit-store")),
                        "Bad initial original reached publication or reported the wrong limit");
                Files.delete(f.root.resolve(name));
            }
            try (DocumentStore store = DocumentStore.openMixed(f.root, Integer.MAX_VALUE)) {
                var engine = store.getSearchEngine();
                var old = engine.findIndexedContent("a.txt");
                f.write("a.txt", utf8("unpublished"));
                createSizedFile(f.root.resolve("z.pdf"), 1_048_577);
                check(expect(DocumentExtractionException.class, store::reload).reason()
                        == DocumentExtractionException.Reason.INPUT_LIMIT, "Reload missed parser cap");
                Files.delete(f.root.resolve("z.pdf"));
                createSizedFile(f.root.resolve("z.txt"), 33_554_432);
                limit("original byte", store::reload);
                check(engine.findIndexedContent("a.txt") == old && engine.findIndexedContent("z.txt") == null
                        && store.listDocumentNames().equals(List.of("a.txt")), "Failed reload published a partial candidate");
            }
        }
    }

    private static void createSizedFile(Path path, long size) throws IOException {
        try (var channel = FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE,
                StandardOpenOption.SPARSE)) {
            channel.position(size - 1);
            channel.write(ByteBuffer.wrap(new byte[] {'x'}));
        }
    }

    private static void completedCandidate() throws Exception {
        var engine = new SearchEngine();
        var candidate = engine.new Candidate();
        candidate.add("a.txt", DocumentFormat.TXT, utf8("old"), "old", 1);
        engine.publish(candidate.finish());
        expect(IllegalStateException.class, candidate::finish);
        expect(IllegalStateException.class,
                () -> candidate.add("b.txt", DocumentFormat.TXT, utf8("fresh"), "fresh", 1));
        check(engine.getDocumentCount() == 1 && engine.search("fresh").isEmpty()
                && engine.search("old").size() == 1, "Completed candidate changed the published index");
    }

    private static void countLimit() throws Exception {
        try (Fixture f = new Fixture()) {
            for (int i = 0; i < 250; i++) { f.write(i + ".txt", new byte[0]); }
            try (DocumentStore store = DocumentStore.openMixed(f.root)) {
                check(store.listDocumentNames().size() == 250, "Exact count cap");
                limit("count", () -> store.add("overflow.txt", new byte[0]));
            }
            f.write("overflow.txt", new byte[0]);
            limit("count", () -> { try (var ignored = DocumentStore.openMixed(f.root)) {} });
            try (DocumentStore txt = new DocumentStore(f.root)) {
                check(txt.listDocumentNames().size() == 251, "Mixed count cap leaked into TXT mode");
            }
        }
    }

    private static void originalLimit() throws Exception {
        try (Fixture f = new Fixture()) {
            byte[] exact = PdfTextExtractorTests.exactLimitPdf();
            for (int i = 0; i < 31; i++) { f.write(i + ".pdf", exact); }
            f.write("last.pdf", Arrays.copyOf(exact, exact.length - 1));
            try (DocumentStore store = DocumentStore.openMixed(f.root, Integer.MAX_VALUE)) {
                var allowed = new CountingStream(1);
                store.add("tail.txt", allowed);
                check(allowed.consumed == 1 && !allowed.closed && store.listDocumentNames().size() == 33,
                        "Exact aggregate byte cap");
                var over = new CountingStream(64L * 1024 * 1024);
                limit("original byte", () -> store.add("overflow.txt", over));
                check(over.consumed == 1 && !over.closed && !Files.exists(f.root.resolve("overflow.txt")),
                        "Full collection consumed more than the proof byte");
                var replacement = new CountingStream(1);
                store.replace("tail.txt", replacement);
                check(replacement.consumed == 1 && !replacement.closed
                        && Arrays.equals(Files.readAllBytes(f.root.resolve("tail.txt")), utf8("x")),
                        "Replacement did not receive its original byte allowance");
                var oversized = new CountingStream(64L * 1024 * 1024);
                var before = store.getSearchEngine().findIndexedContent("tail.txt");
                limit("original byte", () -> store.replace("tail.txt", oversized));
                check(oversized.consumed == 2 && !oversized.closed
                        && store.getSearchEngine().findIndexedContent("tail.txt") == before
                        && Arrays.equals(Files.readAllBytes(f.root.resolve("tail.txt")), utf8("x")),
                        "Oversized replacement read beyond its allowance or changed the original");
            }
        }
    }

    private static void textLimit() throws Exception {
        try (Fixture f = new Fixture()) {
            byte[] half = utf8(" ".repeat(999_998) + "🙂");
            f.write("a.txt", half);
            f.write("b.txt", half);
            try (DocumentStore store = DocumentStore.openMixed(f.root)) {
                check(store.getSearchEngine().findIndexedContent("a.txt").extractedText().length() == 1_000_000,
                        "UTF-16 units at boundary");
                limit("canonical text", () -> store.add("overflow.txt", utf8(" ")));
            }
        }
    }

    private static void positionLimit() throws Exception {
        try (Fixture f = new Fixture()) {
            f.write("positions.txt", utf8("a ".repeat(500_000)));
            try (DocumentStore store = DocumentStore.openMixed(f.root)) {
                SearchEngine engine = store.getSearchEngine();
                check(engine.getPositionalPostings("a").get(1).size() == 500_000 && engine.getTotalTokens() == 0,
                        "Stop words did not count as positions");
                limit("tokenizer position", () -> store.add("overflow.txt", utf8("a")));
                check(engine.getDocumentCount() == 1, "Position cap changed state");
            }
        }
    }

    private static void names() throws Exception {
        try (Fixture f = new Fixture(); DocumentStore store = DocumentStore.openMixed(f.root)) {
            byte[] docx = DocxTextExtractorTests.documentWithText(COMMON);
            for (String name : List.of("../x.docx", "sub\\x.docx", "LPT¹.pdf", "con.a.docx", "x\u0007.pdf",
                    ".pdf", "x.docx.", "x.pdf.exe", "x.doc", "x.DOC", " x.pdf")) {
                expect(IllegalArgumentException.class, () -> store.add(name, docx));
            }
            store.add("caf\u00e9.DoCx", docx);
            expect(FileAlreadyExistsException.class, () -> store.add("cafe\u0301.docx", docx));
            expect(NoSuchFileException.class, () -> store.delete("cafe\u0301.docx"));
            Files.createDirectory(f.root.resolve("unsafe.pdf"));
            expect(IOException.class, store::reload);
            expect(IOException.class, () -> store.add("safe.txt", utf8("safe")));
            check(store.listDocumentNames().equals(List.of("caf\u00e9.DoCx"))
                    && !Files.exists(f.root.resolve("safe.txt")) && Files.isDirectory(f.root.resolve("unsafe.pdf")),
                    "Unsafe entry changed published or stored originals");
        }
    }

    private static void isolation() throws Exception {
        try (Fixture f = new Fixture(); DocumentStore txt = new DocumentStore(f.root)) {
            byte[] pdf = PdfTextExtractorTests.pdf(COMMON);
            expect(IllegalArgumentException.class, () -> txt.add("file.pdf", pdf));
            expect(IllegalArgumentException.class, () -> txt.add("file.doc", pdf));
            txt.add("first.txt", utf8("fixture"));
            f.write("file.pdf", pdf);
            expect(IOException.class, txt::reload);
            SearchEngine fixed = new SearchEngine();
            fixed.buildIndex(f.root.toString());
            check(fixed.getDocumentCount() == 1 && fixed.search("fixture").size() == 1, "Fixed loader broadened");
            expect(IOException.class, () -> txt.getSearchEngine().buildIndex(f.root.toString()));
            check(txt.getSearchEngine().findIndexedContent("file.pdf") == null, "TXT engine was changed");
        }
    }

    private static void interference() throws Exception {
        try (Fixture f = new Fixture()) {
            byte[] first = PdfTextExtractorTests.pdf(COMMON);
            byte[] next = PdfTextExtractorTests.pdf("intended");
            byte[] external = PdfTextExtractorTests.pdf("external");
            f.write("target.pdf", first);
            try (DocumentStore store = new DocumentStore(f.root, 1_048_576, DocumentStore.Admission.MIXED,
                    () -> f.write("target.pdf", external))) {
                SearchEngine engine = store.getSearchEngine();
                var old = engine.findIndexedContent("target.pdf");
                var failure = expect(IOException.class, () -> store.replace("target.pdf", next));
                check(failure.getMessage().contains("rollback failed") && failure.getSuppressed().length == 1,
                        "Interference did not require recovery");
                check(Arrays.equals(external, Files.readAllBytes(f.root.resolve("target.pdf")))
                        && engine.findIndexedContent("target.pdf") == old, "External content overwritten or old state lost");
                expect(IOException.class, () -> store.delete("target.pdf"));
                store.reload();
                check(engine.findIndexedContent("target.pdf").extractedText().equals("external"), "Reload did not recover");
                store.add("separate.txt", utf8("postrecovery"));
                check(engine.search("postrecovery").size() == 1, "Mutations remained blocked after reload");
            }
        }
    }

    private static void links() throws Exception {
        try (Fixture f = new Fixture(); DocumentStore store = DocumentStore.openMixed(f.root)) {
            Path outside = f.root.resolveSibling(f.root.getFileName() + "-outside.pdf");
            try {
                byte[] pdf = PdfTextExtractorTests.pdf(COMMON);
                Files.write(outside, pdf);
                try { Files.createSymbolicLink(f.root.resolve("link.pdf"), outside); }
                catch (IOException | UnsupportedOperationException | SecurityException unavailable) {
                    skipped++;
                    System.out.println("SKIP: Mixed symlink rejection (creation unavailable): " + unavailable);
                    return;
                }
                run("Mixed reload and mutation reject linked originals", () -> {
                    expect(IOException.class, store::reload);
                    expect(IOException.class, () -> store.add("safe.txt", utf8("safe")));
                    check(store.getSearchEngine().getDocumentCount() == 0 && Arrays.equals(pdf, Files.readAllBytes(outside)),
                            "Link was followed or modified");
                });
            } finally { Files.deleteIfExists(outside); }
        }
    }

    private static void verify(SearchEngine engine, String name, int id, DocumentFormat format, String mime,
                               String text, byte[] expected) {
        var value = engine.findIndexedContent(name);
        check(value != null && value.document().getFilename().equals(name) && value.document().getId() == id, "Metadata");
        check(value.format() == format && value.format().originalMediaType().equals(mime), "Format or media type");
        check(value.extractedText().equals(text), "Canonical text: " + value.extractedText());
        var bytes = value.copyOriginalBytes();
        check(Arrays.equals(bytes, expected), "Original bytes");
        bytes[0] ^= 1;
        check(Arrays.equals(engine.getIndexedDocumentBytes(name), expected), "Defensive byte copy");
    }

    private static void limit(String name, Check action) throws Exception {
        check(expect(IOException.class, action).getMessage().contains(name), "Wrong limit for " + name);
    }

    private static <T extends Exception> T expect(Class<T> type, Check action) throws Exception {
        try { action.run(); }
        catch (Exception failure) {
            if (type.isInstance(failure)) { return type.cast(failure); }
            throw failure;
        }
        throw new AssertionError("Expected " + type.getSimpleName());
    }

    private static List<String> names(List<Document> documents) {
        return documents.stream().map(Document::getFilename).toList();
    }

    private static byte[] utf8(String text) { return text.getBytes(StandardCharsets.UTF_8); }
    private static long bits(double score) { return Double.doubleToLongBits(score); }
    private static void check(boolean condition, String message) {
        if (!condition) { throw new AssertionError(message); }
    }

    private static void run(String name, Check test) {
        try {
            test.run();
            passed++;
            System.out.println("PASS: " + name);
        } catch (Exception | AssertionError error) {
            failed++;
            System.out.println("FAIL: " + name);
            error.printStackTrace(System.out);
        }
    }

    private static final class CountingStream extends java.io.InputStream {
        private final long size;
        private long consumed;
        private boolean closed;

        CountingStream(long size) { this.size = size; }

        @Override public int read() {
            if (consumed == size) { return -1; }
            consumed++;
            return 'x';
        }

        @Override public int read(byte[] bytes, int offset, int length) {
            if (length == 0) { return 0; }
            if (consumed == size) { return -1; }
            int count = (int) Math.min(length, size - consumed);
            Arrays.fill(bytes, offset, offset + count, (byte) 'x');
            consumed += count;
            return count;
        }

        @Override public void close() { closed = true; }
    }

    private static final class Fixture implements AutoCloseable {
        private final Path root = Files.createTempDirectory("iit-mixed-");
        Fixture() throws IOException {}
        void write(String name, byte[] content) throws IOException { Files.write(root.resolve(name), content); }
        @Override public void close() throws IOException {
            try (var entries = Files.walk(root)) {
                for (Path path : entries.sorted(Comparator.reverseOrder()).toList()) { Files.delete(path); }
            }
        }
    }
}
