import edu.du.iit.spl1.docworker.protocol.BijoyRequest;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import edu.du.iit.spl1.docworker.protocol.Frame;

/**
 * One exclusively owned managed collection. Keep its directory private to this
 * store while open; the file lock coordinates cooperating stores, not arbitrary
 * filesystem writers. Use reload() to reconcile intentional offline changes.
 *
 * Visible originals and private Bijoy settings are the restart source of truth.
 * Atomic moves require a supporting filesystem. An interrupted, unacknowledged
 * change may survive and be loaded on reopening.
 * Staging and backup files remain private until the next mutation reclaims them.
 * Invalid names/content raise IllegalArgumentException; storage, existence and
 * recovery failures raise IOException. No operation accepts a caller-supplied path.
 */
public final class DocumentStore implements AutoCloseable {
    /** Default per-document limit, also checked when opening or reloading files. */
    public static final int DEFAULT_MAX_DOCUMENT_BYTES = 1024 * 1024;
    // Mirror the DOCX extractor's private input cap.
    static final int DEFAULT_MIXED_DOCUMENT_BYTES = DocxTextExtractor.MAX_INPUT;
    static final int MAX_MIXED_DOCUMENTS = 250;
    private static final int MAX_MIXED_BYTES = 33_554_432;
    private static final int MAX_MIXED_TEXT_UNITS = 2_000_000;
    private static final int MAX_MIXED_POSITIONS = 500_000;
    private static final String WORK_DIRECTORY = ".iit-store";
    private static final String SETTINGS = "bijoy-settings";
    private static final String SETTINGS_MARKER = "bijoy-configured";
    private static final String SETTINGS_NEXT = "bijoy-next";
    private static final byte[] MARKER = {1};
    private static final Set<String> WORK_FILES = Set.of("lock", "next", "previous",
            SETTINGS, SETTINGS_MARKER, SETTINGS_NEXT);
    private final Path root;
    private final Path work;
    private final int maxDocumentBytes;
    private final int maxTxtBytes;
    private final Admission admission;
    private final LegacyDocAdapter legacyDoc;
    private final DocumentOcr ocr;
    private final AfterMove afterMove;
    private final SearchEngine engine = new SearchEngine(true);
    private final Object rootKey;
    private final Object workKey;
    private FileChannel lockChannel;
    private FileLock collectionLock;
    private Object lockKey;
    private Map<String, ManagedBijoyMetadata.Selection> publishedSettings = Map.of();
    private volatile boolean closed;
    private volatile boolean recoveryRequired;

    enum Admission {
        TXT_ONLY, MIXED, RESTRICTED_DOC;

        DocumentFormat format(String name) {
            String extension = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
            if (this == TXT_ONLY && !extension.equals("txt")) {
                throw new IllegalArgumentException("A safe .txt filename is required.");
            }
            return switch (extension) {
                case "txt" -> DocumentFormat.TXT;
                case "pdf" -> DocumentFormat.PDF;
                case "docx" -> DocumentFormat.DOCX;
                case "png" -> DocumentFormat.PNG;
                case "jpeg", "jpg" -> DocumentFormat.JPEG;
                case "doc" -> {
                    if (this != RESTRICTED_DOC) {
                        throw new IllegalArgumentException("Managed DOC admission is disabled.");
                    }
                    yield DocumentFormat.DOC;
                }
                default -> throw new IllegalArgumentException("Unsupported managed document extension.");
            };
        }
    }

    @FunctionalInterface
    interface AfterMove {
        // Package-local seam for deterministic filesystem interference tests.
        void verify() throws IOException;
        default void beforeOriginalMove() throws IOException {}
    }

    public DocumentStore(Path directory) throws IOException {
        this(directory, DEFAULT_MAX_DOCUMENT_BYTES);
    }

    /** Creates the directory if absent; its parent must already exist. */
    public DocumentStore(Path directory, int maxDocumentBytes) throws IOException {
        this(directory, maxDocumentBytes, Admission.TXT_ONLY, () -> {});
    }

    /** Opens an explicit core-only TXT, PDF and DOCX collection. */
    public static DocumentStore openMixed(Path directory) throws IOException {
        return new DocumentStore(directory, DEFAULT_MIXED_DOCUMENT_BYTES, Admission.MIXED, () -> {}, null, DEFAULT_MAX_DOCUMENT_BYTES);
    }

    public static DocumentStore openMixed(Path directory, int maxDocumentBytes) throws IOException {
        return new DocumentStore(directory, maxDocumentBytes, Admission.MIXED, () -> {});
    }

    DocumentStore(Path directory, int maxDocumentBytes, Admission admission, AfterMove afterMove)
            throws IOException {
        this(directory, maxDocumentBytes, admission, afterMove, null);
    }

    /** Internal opt-in. The caller owns the verified worker adapter and must keep it open. */
    static DocumentStore openRestrictedDoc(Path directory, LegacyDocAdapter worker) throws IOException {
        return new DocumentStore(directory, DEFAULT_MIXED_DOCUMENT_BYTES, Admission.RESTRICTED_DOC,
                () -> {}, Objects.requireNonNull(worker), DEFAULT_MAX_DOCUMENT_BYTES);
    }

    static DocumentStore openRestrictedDoc(Path directory, int limit, LegacyDocAdapter worker) throws IOException {
        return new DocumentStore(directory, limit, Admission.RESTRICTED_DOC, () -> {}, Objects.requireNonNull(worker));
    }

    DocumentStore(Path directory, int maxDocumentBytes, Admission admission, AfterMove afterMove,
                  LegacyDocAdapter worker) throws IOException {
        this(directory, maxDocumentBytes, admission, afterMove, worker, maxDocumentBytes);
    }

    private DocumentStore(Path directory, int maxDocumentBytes, Admission admission, AfterMove afterMove,
                          LegacyDocAdapter worker, int maxTxtBytes) throws IOException {
        this(directory, maxDocumentBytes, admission, afterMove, worker, maxTxtBytes, null);
    }

    static DocumentStore openWithOcr(Path directory, LegacyDocAdapter doc, DocumentOcr ocr) throws IOException {
        return new DocumentStore(directory, DEFAULT_MIXED_DOCUMENT_BYTES,
                doc == null ? Admission.MIXED : Admission.RESTRICTED_DOC, () -> {}, doc, DEFAULT_MAX_DOCUMENT_BYTES, ocr);
    }

    private DocumentStore(Path directory, int maxDocumentBytes, Admission admission, AfterMove afterMove,
                          LegacyDocAdapter worker, int maxTxtBytes, DocumentOcr ocr) throws IOException {
        if (directory == null || maxDocumentBytes < 1) {
            throw new IllegalArgumentException("A directory and positive document size limit are required.");
        }
        this.maxDocumentBytes = maxDocumentBytes;
        this.maxTxtBytes = maxTxtBytes;
        this.admission = Objects.requireNonNull(admission);
        if ((admission == Admission.RESTRICTED_DOC) != (worker != null)) {
            throw new IllegalArgumentException("Restricted DOC requires an isolated worker.");
        }
        this.legacyDoc = worker;
        this.ocr = ocr;
        this.afterMove = Objects.requireNonNull(afterMove);
        root = directory.toAbsolutePath().normalize();
        checkDirectories(root.getParent());
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) { Files.createDirectory(root); }
        checkDirectories(root);
        rootKey = attributes(root).fileKey();
        work = root.resolve(WORK_DIRECTORY);
        // Reject unsuitable legacy collections before creating private bookkeeping.
        SearchEngine.EngineState legacyInitial = null;
        if (!Files.exists(work, LinkOption.NOFOLLOW_LINKS)) {
            legacyInitial = prepareVisible(Map.of());
            Files.createDirectory(work);
        }
        checkDirectories(work);
        workKey = attributes(work).fileKey();
        try {
            checkWorkFiles();
            lockChannel = FileChannel.open(work.resolve("lock"), StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
            try { collectionLock = lockChannel.tryLock(); }
            catch (OverlappingFileLockException busy) {
                throw new IOException("Managed collection is already open.", busy);
            }
            if (collectionLock == null) { throw new IOException("Managed collection is already open."); }
            lockKey = attributes(work.resolve("lock")).fileKey();
            rebuild(legacyInitial);
        } catch (IOException | RuntimeException | Error failure) {
            try { if (lockChannel != null) { lockChannel.close(); } }
            catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    /** Retrieval access only. Rebuild this owned engine through reload(). */
    public SearchEngine getSearchEngine() { return engine; }

    /** Published inventory only; offline changes require reload(). */
    public List<String> listDocumentNames() throws IOException {
        ensureUsable();
        return engine.snapshot().names().stream().sorted().toList();
    }

    public int getMaxDocumentBytes() { return maxDocumentBytes; }

    int maxDocumentBytes(DocumentFormat format) {
        return inputLimit(format, Integer.MAX_VALUE).bytes();
    }

    boolean admitsMixedFormats() { return admission != Admission.TXT_ONLY; }

    static final class CollectionLimitException extends IOException {
        CollectionLimitException(String message) { super(message); }
    }

    public synchronized void add(String filename, byte[] content) throws IOException {
        add(filename, byteInput(content));
    }

    /** The caller owns the stream; at most limit+1 bytes are consumed. */
    public synchronized void add(String filename, InputStream content) throws IOException {
        ensureUsable();
        DocumentFormat format = validateFilename(filename);
        change(filename, format, readInput(content, format, null), Operation.ADD, null);
    }

    public synchronized void replace(String filename, byte[] content) throws IOException {
        replace(filename, byteInput(content));
    }

    /** The caller owns the stream. A successful default replacement clears any Bijoy selection. */
    public synchronized void replace(String filename, InputStream content) throws IOException {
        ensureUsable();
        DocumentFormat format = validateFilename(filename);
        change(filename, format, readInput(content, format, filename), Operation.REPLACE, null);
    }

    synchronized void addBijoyDocx(String filename, byte[] content, DocxBijoySelection.Selection selection)
            throws IOException {
        ensureUsable();
        requireFormat(filename, DocumentFormat.DOCX);
        change(filename, DocumentFormat.DOCX, readInput(byteInput(content), DocumentFormat.DOCX, null),
                Operation.ADD, Objects.requireNonNull(selection));
    }

    synchronized void replaceBijoyDocx(String filename, byte[] content, DocxBijoySelection.Selection selection)
            throws IOException {
        ensureUsable();
        requireFormat(filename, DocumentFormat.DOCX);
        change(filename, DocumentFormat.DOCX, readInput(byteInput(content), DocumentFormat.DOCX, filename),
                Operation.REPLACE, Objects.requireNonNull(selection));
    }

    /** Accepts a caller-selected subset of ranges discovered by the isolated DOC worker. */
    synchronized void addBijoyDoc(String filename, byte[] content, BijoyRequest.Selection selection)
            throws IOException {
        ensureUsable();
        requireFormat(filename, DocumentFormat.DOC);
        change(filename, DocumentFormat.DOC, readInput(byteInput(content), DocumentFormat.DOC, null),
                Operation.ADD, new ManagedBijoyMetadata.DocSelection(selection));
    }

    synchronized void replaceBijoyDoc(String filename, byte[] content, BijoyRequest.Selection selection)
            throws IOException {
        ensureUsable();
        requireFormat(filename, DocumentFormat.DOC);
        change(filename, DocumentFormat.DOC, readInput(byteInput(content), DocumentFormat.DOC, filename),
                Operation.REPLACE, new ManagedBijoyMetadata.DocSelection(selection));
    }

    private void requireFormat(String name, DocumentFormat format) {
        if (validateFilename(name) != format) {
            throw new IllegalArgumentException("Bijoy selection requires a managed " + format + ".");
        }
    }

    public synchronized void delete(String filename) throws IOException {
        ensureUsable();
        DocumentFormat format = validateFilename(filename);
        change(filename, format, null, Operation.DELETE, null);
    }

    /** Validates the whole collection before rebuilding; failed builds keep the old snapshot. */
    public synchronized void reload() throws IOException {
        ensureOpen();
        checkLocations();
        rebuild(null);
        recoveryRequired = false;
    }

    synchronized void requireAvailableName(String filename) throws IOException {
        ensureUsable();
        requireAvailableName(filename, engine.snapshot());
    }

    private static void requireAvailableName(String filename, SearchEngine.EngineState state) throws FileAlreadyExistsException {
        for (String existing : state.names()) {
            if (collides(existing, filename)) { throw new FileAlreadyExistsException(filename); }
        }
    }

    private enum Operation { ADD, REPLACE, DELETE }

    private void change(String filename, DocumentFormat format, byte[] content, Operation operation,
                        ManagedBijoyMetadata.Selection selection)
            throws IOException {
        ExtractedDocument text = content == null ? null : extract(format, content, selection);
        SearchEngine.EngineState published = engine.snapshot();
        verifyVisible(published, publishedSettings);
        IndexedContent old = published.find(filename);
        if (operation == Operation.ADD) {
            requireAvailableName(filename, published);
        } else if (old == null) { throw new NoSuchFileException(filename); }

        List<String> names = new ArrayList<>(published.names());
        if (operation == Operation.DELETE) { names.remove(filename); }
        if (operation == Operation.ADD) { names.add(filename); }
        Collections.sort(names);
        SearchEngine.EngineState candidate;
        try {
            Preparation preparation = new Preparation(names.size());
            for (String name : names) {
                if (name.equals(filename)) {
                    preparation.add(name, format, content, text);
                } else {
                    // Exact visible-byte verification established that this canonical
                    // text still represents the original owned by the current generation.
                    IndexedContent unchanged = published.find(name);
                    preparation.add(unchanged);
                }
            }
            candidate = preparation.finish();
        } catch (RuntimeException failure) {
            throw new IOException("Document preparation failed; previous disk content and index were preserved.", failure);
        }

        Path target = root.resolve(filename);
        Path next = work.resolve("next");
        Path previous = work.resolve("previous");
        byte[] oldBytes = old == null ? null : old.copyOriginalBytes();
        var previousSettings = new ManagedBijoyMetadata.State(publishedSettings, null);
        boolean metadataUpdate = selection != null || publishedSettings.containsKey(filename);
        var journal = metadataUpdate ? new ManagedBijoyMetadata.State(publishedSettings,
                new ManagedBijoyMetadata.Pending(filename, ManagedBijoyMetadata.fingerprint(oldBytes),
                        ManagedBijoyMetadata.fingerprint(content), selection)) : null;
        var nextSettings = metadataUpdate ? journal.settle(true) : previousSettings;
        byte[] journalBytes = metadataUpdate ? ManagedBijoyMetadata.encode(journal) : null;
        byte[] settledBytes = metadataUpdate ? ManagedBijoyMetadata.encode(nextSettings) : null;
        checkLocations();
        // Leftovers are never replayed. Retain at most these two files so no
        // fallible cleanup is needed after publication.
        clearWorkFiles();
        if (content != null) { stage(next, content); }
        if (operation == Operation.REPLACE) { stage(previous, oldBytes); }
        checkLocations();
        requireBytes(target, oldBytes);

        try {
            if (metadataUpdate) {
                initializeSettings();
                publishSettingsFile(SETTINGS, journalBytes);
                afterMove.beforeOriginalMove();
            }
            if (operation == Operation.DELETE) { atomicMove(target, previous); }
            else { atomicMove(next, target); }
            afterMove.verify();
            verifyOriginals(candidate);
            if (metadataUpdate) {
                if (!readSettings().equals(journal)) { throw new IOException("Managed Bijoy journal changed."); }
                publishSettingsFile(SETTINGS, settledBytes);
            } else {
                verifySettings(previousSettings.settings());
            }
        } catch (IOException | RuntimeException failure) {
            rollback(target, previous, oldBytes, content, published, previousSettings, journal, failure);
        }
        publishedSettings = nextSettings.settings();
        engine.publish(candidate);
    }

    private void rollback(Path target, Path previous, byte[] oldBytes, byte[] content,
                          SearchEngine.EngineState published, ManagedBijoyMetadata.State previousSettings,
                          ManagedBijoyMetadata.State journal, Exception failure) throws IOException {
        try {
            checkLocations();
            // A failed atomic move may have left the original in place.
            // Inspect before restoring and preserve unexpected external content.
            if (!hasBytes(target, oldBytes)) {
                requireBytes(target, content);
                if (oldBytes == null) { Files.delete(target); }
                else {
                    requireBytes(previous, oldBytes);
                    atomicMove(previous, target);
                }
            }
            verifyOriginals(published);
            if (journal != null && readSettings().equals(journal)) { persistSettings(previousSettings); }
            verifySettings(previousSettings.settings());
        } catch (IOException | RuntimeException rollback) {
            recoveryRequired = true;
            IOException problem = new IOException(
                    "Document update failed and rollback failed; repair the collection and call reload().", failure);
            problem.addSuppressed(rollback);
            throw problem;
        }
        throw new IOException("Document update failed; previous disk content and index were preserved.", failure);
    }

    private SearchEngine.EngineState prepareVisible(Map<String, ManagedBijoyMetadata.Selection> settings)
            throws IOException {
        List<String> names = visibleNames();
        if (!new HashSet<>(names).containsAll(settings.keySet())) {
            throw new IOException("Managed Bijoy settings reference a missing document.");
        }
        Collections.sort(names);
        Preparation preparation = new Preparation(names.size());
        for (String name : names) {
            DocumentFormat format = admission.format(name);
            byte[] bytes = readStoredOriginal(root.resolve(name), inputLimit(format, preparation.remainingBytes()));
            ExtractedDocument text;
            try { text = extract(format, bytes, settings.get(name)); }
            catch (IllegalArgumentException invalid) {
                throw new IOException("Managed collection contains an invalid document.", invalid);
            }
            preparation.add(name, format, bytes, text);
        }
        return preparation.finish();
    }

    private final class Preparation {
        private final SearchEngine.Candidate candidate = engine.new Candidate(admission != Admission.TXT_ONLY);
        private long originalBytes;
        private long textUnits;
        private int remainingPositions = admission == Admission.TXT_ONLY ? Integer.MAX_VALUE : MAX_MIXED_POSITIONS;

        Preparation(int size) throws IOException {
            if (admission != Admission.TXT_ONLY && size > MAX_MIXED_DOCUMENTS) {
                throw new CollectionLimitException("Managed collection exceeds the document count limit.");
            }
        }

        int remainingBytes() {
            return admission != Admission.TXT_ONLY ? (int) (MAX_MIXED_BYTES - originalBytes) : Integer.MAX_VALUE;
        }

        void add(String name, DocumentFormat format, byte[] bytes, ExtractedDocument text) throws IOException {
            account(bytes.length, text.text().length());
            int positions = candidate.add(name, format, bytes, text, remainingPositions);
            if (admission != Admission.TXT_ONLY) { remainingPositions -= positions; }
        }

        void add(IndexedContent original) throws IOException {
            account(original.originalSize(), original.extractedText().length());
            int positions = candidate.add(original, remainingPositions);
            if (admission != Admission.TXT_ONLY) { remainingPositions -= positions; }
        }

        private void account(int size, int units) throws IOException {
            if (admission == Admission.TXT_ONLY) { return; }
            if (size > remainingBytes()) { throw collectionByteLimit(); }
            originalBytes += size;
            textUnits += units;
            if (textUnits > MAX_MIXED_TEXT_UNITS) {
                throw new CollectionLimitException("Managed collection exceeds the canonical text limit.");
            }
        }

        SearchEngine.EngineState finish() { return candidate.finish(); }
    }

    private List<String> visibleNames() throws IOException {
        List<String> names = new ArrayList<>();
        try (var entries = Files.newDirectoryStream(root)) {
            for (Path path : entries) {
                String name = path.getFileName().toString();
                if (name.equals(WORK_DIRECTORY)) {
                    checkDirectories(path);
                    continue;
                }
                try { validateFilename(name); }
                catch (IllegalArgumentException invalid) {
                    throw new IOException("Managed collection contains an invalid filename.", invalid);
                }
                requireRegularFile(path);
                for (String seen : names) {
                    if (collides(seen, name)) { throw new IOException("Managed collection contains colliding filenames."); }
                }
                names.add(name);
                if (admission != Admission.TXT_ONLY && names.size() > MAX_MIXED_DOCUMENTS) {
                    throw new CollectionLimitException("Managed collection exceeds the document count limit.");
                }
            }
        }
        return names;
    }

    private void verifyVisible(SearchEngine.EngineState expected,
                               Map<String, ManagedBijoyMetadata.Selection> settings) throws IOException {
        verifyOriginals(expected);
        verifySettings(settings);
    }

    private void verifyOriginals(SearchEngine.EngineState expected) throws IOException {
        checkLocations();
        List<String> names;
        try { names = visibleNames(); }
        catch (CollectionLimitException drift) {
            throw new IOException("Collection changed outside DocumentStore; call reload().", drift);
        }
        if (!expected.names().equals(new HashSet<>(names))) {
            throw new IOException("Collection changed outside DocumentStore; call reload().");
        }
        byte[] buffer = new byte[8192];
        for (String name : names) {
            IndexedContent content = expected.find(name);
            Path path = root.resolve(name);
            if (requireRegularFile(path).size() != content.originalSize()) { throw changedCollection(); }
            try (var channel = Files.newByteChannel(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
                if (!content.matchesOriginal(java.nio.channels.Channels.newInputStream(channel), buffer)) {
                    throw changedCollection();
                }
            }
        }
        checkLocations();
    }

    private static IOException changedCollection() {
        return new IOException("Collection changed outside DocumentStore; call reload().");
    }

    private InputStream byteInput(byte[] bytes) {
        if (bytes == null || bytes.length > maxDocumentBytes) {
            throw new IllegalArgumentException("Document is missing or exceeds the byte limit.");
        }
        return new ByteArrayInputStream(bytes);
    }

    private enum LimitKind { DOCUMENT, PDF, DOCX, DOC, IMAGE, COLLECTION }

    private record InputLimit(int bytes, LimitKind kind) {
        void reject(boolean stored) throws IOException {
            switch (kind) {
                case PDF -> throw new DocumentExtractionException(DocumentExtractionException.Reason.INPUT_LIMIT);
                case DOCX -> throw new DocumentExtractionException(DocumentExtractionException.Reason.DOCX_INPUT_LIMIT);
                case DOC -> throw new DocumentExtractionException(DocumentExtractionException.Reason.DOC_INPUT_LIMIT);
                case IMAGE -> throw OcrWorker.error("OCR_LIMIT");
                case COLLECTION -> throw collectionByteLimit();
                case DOCUMENT -> {
                    if (stored) { throw new IOException("Stored document exceeds the byte limit."); }
                    throw new IllegalArgumentException("Document exceeds the byte limit.");
                }
            }
        }
    }

    private static CollectionLimitException collectionByteLimit() {
        return new CollectionLimitException("Managed collection exceeds the original byte limit.");
    }

    private InputLimit inputLimit(DocumentFormat format, int remainingBytes) {
        int parserLimit = switch (format) {
            case TXT -> maxTxtBytes;
            case PDF -> PdfTextExtractor.MAX_INPUT_BYTES;
            case DOCX -> DocxTextExtractor.MAX_INPUT;
            case DOC -> Frame.MAX_INPUT;
            case PNG, JPEG -> OcrWorker.INPUT;
        };
        if (remainingBytes < Math.min(maxDocumentBytes, parserLimit)) {
            return new InputLimit(remainingBytes, LimitKind.COLLECTION);
        }
        if (parserLimit < maxDocumentBytes && format != DocumentFormat.TXT) {
            return new InputLimit(parserLimit, format == DocumentFormat.PDF ? LimitKind.PDF
                    : format.image() ? LimitKind.IMAGE : format == DocumentFormat.DOC ? LimitKind.DOC : LimitKind.DOCX);
        }
        return new InputLimit(Math.min(maxDocumentBytes, parserLimit), LimitKind.DOCUMENT);
    }

    private byte[] readInput(InputStream input, DocumentFormat format, String replacedName) throws IOException {
        if (input == null) { throw new IllegalArgumentException("Document content is required."); }
        int remainingBytes = Integer.MAX_VALUE;
        if (admission != Admission.TXT_ONLY) {
            SearchEngine.EngineState published = engine.snapshot();
            remainingBytes = MAX_MIXED_BYTES;
            for (String name : published.names()) {
                if (!name.equals(replacedName)) { remainingBytes -= published.find(name).originalSize(); }
            }
        }
        InputLimit limit = inputLimit(format, remainingBytes);
        byte[] bytes = readLimited(input, limit.bytes());
        if (bytes == null) { limit.reject(false); }
        return bytes;
    }

    private byte[] readStoredOriginal(Path path, InputLimit limit) throws IOException {
        if (requireRegularFile(path).size() > limit.bytes()) { limit.reject(true); }
        byte[] bytes = readFile(path, limit.bytes());
        if (bytes == null) { limit.reject(true); }
        return bytes;
    }

    private byte[] readMatchingSize(Path path, int expectedSize) throws IOException {
        if (requireRegularFile(path).size() != expectedSize) { return null; }
        return readFile(path, expectedSize);
    }

    private static byte[] readFile(Path path, int limit) throws IOException {
        try (var channel = Files.newByteChannel(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            return readLimited(java.nio.channels.Channels.newInputStream(channel), limit);
        }
    }

    // A null result means the stream exceeded the limit. Only the proof byte
    // beyond the limit is consumed, without adding it to the stored original.
    private static byte[] readLimited(InputStream input, int limit) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream(Math.min(limit, 8192));
        byte[] buffer = new byte[8192];
        while (true) {
            int count = input.read(buffer, 0, (int) Math.min(buffer.length, (long) limit - output.size() + 1));
            if (count < 0) { return output.toByteArray(); }
            if (count == 0) {
                int value = input.read();
                if (value < 0) { return output.toByteArray(); }
                buffer[0] = (byte) value;
                count = 1;
            }
            if ((long) output.size() + count > limit) { return null; }
            output.write(buffer, 0, count);
        }
    }

    private ExtractedDocument extract(DocumentFormat format, byte[] bytes, ManagedBijoyMetadata.Selection selection)
            throws IOException {
        requireSelectionFormat(format, selection);
        return switch (format) {
            case TXT -> ExtractedDocument.nativeText(decodeText(bytes));
            case PDF -> ocr == null ? PdfTextExtractor.extractManaged(bytes, null) : ocr.extract(format, bytes);
            case PNG, JPEG -> {
                if (ocr == null) { throw OcrWorker.error("OCR_UNAVAILABLE"); }
                yield ocr.extract(format, bytes);
            }
            case DOCX -> ExtractedDocument.nativeText(selection instanceof DocxBijoySelection.Selection docx
                    ? DocxBijoySelection.extract(bytes, docx) : DocxTextExtractor.extract(bytes));
            case DOC -> {
                if (legacyDoc == null) { throw new IOException("Restricted DOC worker is unavailable."); }
                yield ExtractedDocument.nativeText(selection instanceof ManagedBijoyMetadata.DocSelection doc
                        ? legacyDoc.extractBijoy(bytes, doc.ranges()) : legacyDoc.extract(bytes));
            }
        };
    }

    private static String decodeText(byte[] bytes) {
        try {
            String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            if (text.indexOf(0) >= 0) {
                throw new IllegalArgumentException("Text documents must not contain NUL.");
            }
            return text;
        } catch (CharacterCodingException invalid) {
            throw new IllegalArgumentException("Document must contain valid UTF-8.", invalid);
        }
    }

    DocumentFormat validateFilename(String name) {
        validateBasename(name);
        return admission.format(name);
    }

    private static void validateBasename(String name) {
        if (name == null || name.length() > 255 || !name.equals(name.strip())
                || name.lastIndexOf('.') < 1 || name.endsWith(".")
                || !StandardCharsets.UTF_8.newEncoder().canEncode(name)) {
            throw new IllegalArgumentException("A safe filename with an extension is required.");
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (Character.isISOControl(c) || "<>:\"/\\|?*".indexOf(c) >= 0) {
                throw new IllegalArgumentException("Filename contains an unsafe character.");
            }
        }
        String device = name.substring(0, name.indexOf('.')).stripTrailing().toUpperCase(Locale.ROOT);
        if (Set.of("CON", "PRN", "AUX", "NUL", "CONIN$", "CONOUT$", "CLOCK$").contains(device)
                || device.matches("(?:COM|LPT)[1-9\u00b9\u00b2\u00b3]")) {
            throw new IllegalArgumentException("Reserved device names are not allowed.");
        }
    }

    private static boolean collides(String first, String second) {
        return Normalizer.normalize(first, Normalizer.Form.NFC)
                .equalsIgnoreCase(Normalizer.normalize(second, Normalizer.Form.NFC));
    }

    private static BasicFileAttributes attributes(Path path) throws IOException {
        return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    }

    private static BasicFileAttributes requireRegularFile(Path path) throws IOException {
        BasicFileAttributes info = attributes(path);
        if (!info.isRegularFile() || info.isSymbolicLink() || info.isOther()) {
            throw new IOException("Unsafe filesystem entry in managed collection.");
        }
        return info;
    }

    private static void checkDirectories(Path directory) throws IOException {
        if (directory == null) { throw new IOException("A managed directory with an existing parent is required."); }
        for (Path current = directory; current != null; current = current.getParent()) {
            BasicFileAttributes info = attributes(current);
            if (!info.isDirectory() || info.isSymbolicLink() || info.isOther()
                    || !current.toRealPath().equals(current)) {
                throw new IOException("Linked or unsafe directories are not allowed.");
            }
        }
    }

    private void checkLocations() throws IOException {
        checkDirectories(root);
        checkDirectories(work);
        requireRegularFile(work.resolve("lock"));
        if (!Objects.equals(rootKey, attributes(root).fileKey())
                || !Objects.equals(workKey, attributes(work).fileKey())
                || !Objects.equals(lockKey, attributes(work.resolve("lock")).fileKey())) {
            throw new IOException("Managed storage location changed.");
        }
        checkWorkFiles();
    }

    private void checkWorkFiles() throws IOException {
        try (var entries = Files.newDirectoryStream(work)) {
            for (Path entry : entries) {
                if (!WORK_FILES.contains(entry.getFileName().toString())) {
                    throw new IOException("Unexpected managed staging entry; manual recovery is required.");
                }
                requireRegularFile(entry);
            }
        }
    }

    private void clearWorkFiles() throws IOException {
        checkWorkFiles();
        Files.deleteIfExists(work.resolve("next"));
        Files.deleteIfExists(work.resolve("previous"));
    }

    private ManagedBijoyMetadata.State readSettings() throws IOException {
        checkLocations();
        Path marker = work.resolve(SETTINGS_MARKER);
        Path file = work.resolve(SETTINGS);
        boolean configured = !Files.notExists(marker, LinkOption.NOFOLLOW_LINKS);
        if (configured && !Arrays.equals(MARKER, readFile(marker, MARKER.length))) {
            throw new IOException("Invalid managed Bijoy marker.");
        }
        if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) {
            if (configured) { throw new IOException("Managed Bijoy metadata is missing."); }
            return ManagedBijoyMetadata.empty();
        }
        var stored = ManagedBijoyMetadata.decode(readFile(file, ManagedBijoyMetadata.MAX_BYTES));
        if (!configured && !stored.equals(ManagedBijoyMetadata.empty())) {
            throw new IOException("Managed Bijoy marker is missing.");
        }
        return stored;
    }

    private void verifySettings(Map<String, ManagedBijoyMetadata.Selection> expected) throws IOException {
        verifySettings(new ManagedBijoyMetadata.State(expected, null));
    }

    private void verifySettings(ManagedBijoyMetadata.State expected) throws IOException {
        if (!readSettings().equals(expected)) {
            throw new IOException("Managed Bijoy settings changed outside DocumentStore; call reload().");
        }
    }

    private void initializeSettings() throws IOException {
        if (Files.notExists(work.resolve(SETTINGS_MARKER), LinkOption.NOFOLLOW_LINKS)) {
            persistSettings(ManagedBijoyMetadata.empty());
            publishSettingsFile(SETTINGS_MARKER, MARKER);
        }
    }

    private void persistSettings(ManagedBijoyMetadata.State state) throws IOException {
        publishSettingsFile(SETTINGS, ManagedBijoyMetadata.encode(state));
    }

    private void publishSettingsFile(String name, byte[] bytes) throws IOException {
        checkLocations();
        Path staged = work.resolve(SETTINGS_NEXT);
        Files.deleteIfExists(staged);
        stage(staged, bytes);
        atomicMove(staged, work.resolve(name));
    }

    private void rebuild(SearchEngine.EngineState legacyInitial) throws IOException {
        var state = readSettings();
        for (var entry : state.settings().entrySet()) {
            requireSelectionFormat(settingsFormat(entry.getKey()), entry.getValue());
        }
        var pending = state.pending();
        String fingerprint = pending == null ? null : pendingFingerprint(pending);
        // If both hashes match, the same-byte update can be completed safely.
        var settled = pending == null ? state : state.settle(fingerprint.equals(pending.after()));
        var settings = settled.settings();
        var candidate = legacyInitial != null && settings.isEmpty() ? legacyInitial : prepareVisible(settings);
        if (pending != null) {
            IndexedContent original = candidate.find(pending.name());
            if (!fingerprint.equals(ManagedBijoyMetadata.fingerprint(
                    original == null ? null : original.copyOriginalBytes()))) {
                throw new IOException("Managed original changed during Bijoy recovery.");
            }
        }
        verifyOriginals(candidate);
        verifySettings(state);
        // Keep the journal available if validation or worker extraction failed.
        if (pending != null) { persistSettings(settled); }
        publishedSettings = settings;
        engine.publish(candidate);
    }

    private String pendingFingerprint(ManagedBijoyMetadata.Pending pending) throws IOException {
        DocumentFormat format = settingsFormat(pending.name());
        requireSelectionFormat(format, pending.selection());
        Path original = root.resolve(pending.name());
        byte[] bytes = Files.notExists(original, LinkOption.NOFOLLOW_LINKS) ? null
                : readStoredOriginal(original, inputLimit(format, Integer.MAX_VALUE));
        String fingerprint = ManagedBijoyMetadata.fingerprint(bytes);
        if (!fingerprint.equals(pending.after()) && !fingerprint.equals(pending.before())) {
            throw new IOException("Interrupted Bijoy update does not match the managed original.");
        }
        return fingerprint;
    }

    private DocumentFormat settingsFormat(String name) throws IOException {
        try { return validateFilename(name); }
        catch (IllegalArgumentException invalid) { throw new IOException("Invalid managed Bijoy document name.", invalid); }
    }

    private static void requireSelectionFormat(DocumentFormat format, ManagedBijoyMetadata.Selection selection)
            throws IOException {
        if (selection != null && format != selection.format()) {
            throw new IOException("Managed Bijoy selection format does not match the document.");
        }
    }

    private static void stage(Path path, byte[] bytes) throws IOException {
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) { channel.write(buffer); }
            channel.force(true);
        }
    }

    private static void atomicMove(Path from, Path to) throws IOException {
        // No unsafe copy/delete fallback when atomic moves are unavailable.
        Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    private void requireBytes(Path path, byte[] expected) throws IOException {
        if (!hasBytes(path, expected)) { throw new IOException("Document changed during update."); }
    }

    private boolean hasBytes(Path path, byte[] expected) throws IOException {
        if (expected == null) {
            return Files.notExists(path, LinkOption.NOFOLLOW_LINKS);
        }
        return Files.exists(path, LinkOption.NOFOLLOW_LINKS) && Arrays.equals(expected, readMatchingSize(path, expected.length));
    }

    private void ensureOpen() throws IOException {
        if (closed || collectionLock == null || !collectionLock.isValid()) { throw new IOException("Document store is closed."); }
    }

    private void ensureUsable() throws IOException {
        ensureOpen();
        if (recoveryRequired) { throw new IOException("Collection requires recovery and reload() before further changes."); }
    }

    @Override
    public synchronized void close() throws IOException {
        if (!closed) {
            closed = true;
            // Closing the channel releases the lifetime collection lock as well.
            lockChannel.close();
        }
    }
}
