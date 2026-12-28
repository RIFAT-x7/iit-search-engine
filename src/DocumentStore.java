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
            SETTINGS, SETTINGS_MARKER, SETTINGS_NEXT, OrganizationManifest.FILE, OrganizationManifest.STAGED,
            OrganizationManifest.INITIALIZED, OrganizationManifest.INTEGRITY_STAGED,
            OrganizationManifest.VISIBILITY_REQUIRED);
    private final Path root;
    private final Path work;
    private final int maxDocumentBytes;
    private final int maxTxtBytes;
    private final Admission admission;
    private final LegacyDocAdapter legacyDoc;
    private final DocumentOcr ocr;
    private final AfterMove afterMove;
    private final boolean authenticatedDeployment;
    private final SearchEngine engine = new SearchEngine(true);
    private final Object rootKey;
    private final Object workKey;
    private FileChannel lockChannel;
    private boolean organizationInitialized;
    private boolean visibilityRequired;
    private boolean rootProtectionInitialized;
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
        default void beforeVisibilityCommit() throws IOException {}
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
        this(directory, maxDocumentBytes, admission, afterMove, worker, maxTxtBytes, ocr, false);
    }

    static DocumentStore openAuthenticated(Path directory, boolean mixed, LegacyDocAdapter worker, DocumentOcr ocr)
            throws IOException {
        return openAuthenticated(directory, mixed, worker, ocr, () -> {});
    }

    static DocumentStore openAuthenticated(Path directory, boolean mixed, LegacyDocAdapter worker, DocumentOcr ocr,
                                           AfterMove afterMove) throws IOException {
        Admission admission = worker != null ? Admission.RESTRICTED_DOC : mixed ? Admission.MIXED : Admission.TXT_ONLY;
        return new DocumentStore(directory, mixed ? DEFAULT_MIXED_DOCUMENT_BYTES : DEFAULT_MAX_DOCUMENT_BYTES,
                admission, afterMove, worker, DEFAULT_MAX_DOCUMENT_BYTES, ocr, true);
    }

    private DocumentStore(Path directory, int maxDocumentBytes, Admission admission, AfterMove afterMove,
                          LegacyDocAdapter worker, int maxTxtBytes, DocumentOcr ocr, boolean authenticatedDeployment)
            throws IOException {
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
        this.authenticatedDeployment = authenticatedDeployment;
        root = directory.toAbsolutePath().normalize();
        checkDirectories(root.getParent());
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) { Files.createDirectory(root); }
        checkDirectories(root);
        rootKey = attributes(root).fileKey();
        work = root.resolve(WORK_DIRECTORY);
        Path rootProtection = root.resolve(OrganizationManifest.COLLECTION_PROTECTION);
        if (!Files.notExists(rootProtection, LinkOption.NOFOLLOW_LINKS)) {
            if (!authenticatedDeployment || Files.notExists(work, LinkOption.NOFOLLOW_LINKS)
                    || !matchesProtection(rootProtection)) {
                throw new OrganizationManifest.RecoveryException(
                        new IOException("Collection protection requires authenticated HTTPS and its private store."));
            }
            rootProtectionInitialized = true;
        }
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
            // Preserve a damaged collection even if its lock file also went missing.
            if (Files.notExists(work.resolve("lock"), LinkOption.NOFOLLOW_LINKS)) { readOrganizationFiles(); }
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

    static void requireUnprotectedIndexPath(Path collection) throws IOException {
        if (!Files.notExists(collection.resolve(OrganizationManifest.COLLECTION_PROTECTION), LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Protected collections require authenticated HTTPS.");
        }
        Path work = collection.resolve(WORK_DIRECTORY);
        if (Files.notExists(work, LinkOption.NOFOLLOW_LINKS)) { return; }
        checkDirectories(work);
        if (!Files.notExists(work.resolve(OrganizationManifest.VISIBILITY_REQUIRED), LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Protected collections require authenticated HTTPS.");
        }
        Path manifest = work.resolve(OrganizationManifest.FILE);
        if (!Files.notExists(manifest, LinkOption.NOFOLLOW_LINKS)) {
            requireRegularFile(manifest);
            try (var header = new java.io.DataInputStream(Files.newInputStream(manifest, LinkOption.NOFOLLOW_LINKS))) {
                if (header.readInt() != 0x4949544f || header.readInt() >= OrganizationManifest.VISIBILITY_VERSION) {
                    throw new IOException("Protected or unrecognized managed collection.");
                }
            }
        }
    }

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
        var organization = engine.snapshot().organization();
        if (organization.entries().containsKey(filename) || organization.readerVisible().contains(filename)) {
            relocate(filename, null);
        }
        else { change(filename, format, null, Operation.DELETE, null); }
    }

    synchronized SearchEngine.EngineState organizationInventory() throws IOException {
        ensureUsable();
        return engine.snapshot();
    }

    synchronized void createCategory(String label) throws IOException {
        saveOrganization(engine.snapshot().organization().createCategory(label));
    }

    synchronized void renameCategory(String id, String label) throws IOException {
        saveOrganization(engine.snapshot().organization().renameCategory(id, label));
    }

    synchronized void deleteCategory(String id) throws IOException {
        saveOrganization(engine.snapshot().organization().deleteCategory(id));
    }

    synchronized void assignOrganization(String name, String category, List<String> tags) throws IOException {
        ensureUsable();
        validateFilename(name);
        var snapshot = engine.snapshot();
        if (snapshot.find(name) == null) { throw new NoSuchFileException(name); }
        saveOrganization(snapshot.organization().assign(name, category, tags));
    }

    synchronized void enableVisibility() throws IOException {
        if (!authenticatedDeployment) { throw new IllegalArgumentException("Authenticated HTTPS is required."); }
        var snapshot = organizationInventory();
        saveOrganization(snapshot.organization().enableVisibility(snapshot.names()));
    }

    synchronized void setVisibility(String name, DocumentOrganization.Visibility visibility) throws IOException {
        if (!authenticatedDeployment) { throw new IllegalArgumentException("Authenticated HTTPS is required."); }
        var snapshot = organizationInventory();
        validateFilename(name);
        if (snapshot.find(name) == null) { throw new NoSuchFileException(name); }
        saveOrganization(snapshot.organization().setVisibility(name, visibility));
    }

    private void saveOrganization(DocumentOrganization next) throws IOException {
        ensureUsable();
        var snapshot = engine.snapshot();
        verifyOriginals(snapshot);
        settlePublishedOrganization(snapshot);
        if (!next.equals(snapshot.organization())) {
            var candidate = engine.withReaderView(snapshot.withOrganization(next));
            boolean migrating = next.visibilityEnabled() && !snapshot.organization().visibilityEnabled();
            try {
                persistOrganization(new OrganizationManifest.State(next, null), migrating);
            } catch (IOException | RuntimeException failure) {
                if (next.visibilityEnabled()) { recoveryRequired = true; }
                throw failure;
            }
            engine.publish(candidate);
        }
    }

    synchronized void rename(String from, String to) throws IOException {
        ensureUsable();
        DocumentFormat format = validateFilename(from);
        if (validateFilename(to) != format) {
            throw new IllegalArgumentException("The new filename must keep the original document format.");
        }
        relocate(from, to);
    }

    private void relocate(String from, String to) throws IOException {
        var published = engine.snapshot();
        IndexedContent source = published.find(from);
        if (source == null) { throw new NoSuchFileException(from); }
        if (to != null) { requireAvailableName(to, published); }
        verifyOriginals(published);
        settlePublishedOrganization(published);

        List<String> names = new ArrayList<>(published.names());
        names.remove(from);
        if (to != null) { names.add(to); }
        Collections.sort(names);
        Preparation preparation = new Preparation(names.size());
        for (String name : names) {
            preparation.add(name.equals(to) ? source.withDocument(new Document(source.document().getId(), to))
                    : published.find(name));
        }
        var nextOrganization = published.organization().relocate(from, to);
        var candidate = engine.withReaderView(preparation.finish().withOrganization(nextOrganization));
        var nextSettings = relocateSettings(publishedSettings, from, to);
        byte[] original = source.copyOriginalBytes();
        var journal = new OrganizationManifest.State(published.organization(),
                new OrganizationManifest.Relocation(from, to, ManagedBijoyMetadata.fingerprint(original)));
        clearWorkFiles();
        Path oldPath = root.resolve(from);
        Path newPath = to == null ? work.resolve("previous") : root.resolve(to);
        requireBytes(oldPath, original);
        requireBytes(newPath, null);
        persistOrganization(journal);
        try {
            afterMove.beforeOriginalMove();
            requireBytes(newPath, null);
            atomicMove(oldPath, newPath);
            afterMove.verify();
            verifyOriginals(candidate);
            requireBytes(newPath, original);
            verifySettings(publishedSettings);
            if (!readOrganization().equals(journal)) { throw new IOException("Organization journal changed."); }
        } catch (IOException | RuntimeException failure) {
            try {
                checkLocations();
                if (!hasBytes(oldPath, original)) {
                    requireBytes(oldPath, null);
                    requireBytes(newPath, original);
                    atomicMove(newPath, oldPath);
                }
                verifyOriginals(published);
                verifySettings(publishedSettings);
                if (!readOrganization().equals(journal)) { throw new IOException("Organization journal changed."); }
                persistOrganization(new OrganizationManifest.State(published.organization(), null));
            } catch (IOException | RuntimeException rollback) {
                recoveryRequired = true;
                var problem = new IOException("Document relocation failed and requires collection recovery.", failure);
                problem.addSuppressed(rollback);
                throw problem;
            }
            throw new IOException("Document relocation failed; the previous collection was preserved.", failure);
        }
        // The forced journal is the restart record. Settle it before any subsequent
        // mutation (or on reopen); no fallible disk work follows publication.
        publishedSettings = nextSettings;
        engine.publish(candidate);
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
        verifyOriginals(published);
        settlePublishedOrganization(published);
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
            candidate = engine.withReaderView(preparation.finish().withOrganization(published.organization()));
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
        private final SearchEngine.Candidate candidate = engine.new Candidate(authenticatedDeployment || admission != Admission.TXT_ONLY);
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
                if (name.equals(OrganizationManifest.COLLECTION_PROTECTION)) {
                    if (!authenticatedDeployment || !matchesProtection(path)) {
                        throw new IOException("Invalid collection protection marker.");
                    }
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

    private OrganizationManifest.State readOrganization() throws IOException {
        checkLocations();
        return readOrganizationFiles().state();
    }

    private record OrganizationFiles(OrganizationManifest.State state, String digest, boolean verified) {}

    private OrganizationFiles readOrganizationFiles() throws IOException {
        Path manifest = work.resolve(OrganizationManifest.FILE);
        Path marker = work.resolve(OrganizationManifest.INITIALIZED);
        try {
            Path protection = work.resolve(OrganizationManifest.VISIBILITY_REQUIRED);
            boolean protectedCollection = !Files.notExists(protection, LinkOption.NOFOLLOW_LINKS);
            Path witness = root.resolve(OrganizationManifest.COLLECTION_PROTECTION);
            boolean protectedRoot = !Files.notExists(witness, LinkOption.NOFOLLOW_LINKS);
            if ((protectedCollection && (!authenticatedDeployment || !matchesProtection(protection)))
                    || (protectedRoot && (!protectedCollection || !matchesProtection(witness)))
                    || (rootProtectionInitialized && !protectedRoot)
                    || (visibilityRequired && !protectedCollection)) {
                throw new IOException("Protected collection requires authenticated HTTPS and intact visibility metadata.");
            }
            boolean initialized = !Files.notExists(marker, LinkOption.NOFOLLOW_LINKS);
            if (organizationInitialized && !initialized) {
                throw new IOException("Organization initialization marker is missing.");
            }
            if (Files.notExists(manifest, LinkOption.NOFOLLOW_LINKS)) {
                if (initialized || protectedCollection) { throw new IOException("Organization manifest is missing."); }
                return new OrganizationFiles(OrganizationManifest.EMPTY, null, false);
            }
            byte[] bytes = readFile(manifest, OrganizationManifest.MAX_BYTES);
            if (bytes == null) { throw new IOException("Organization manifest exceeds its size limit."); }
            String digest = ManagedBijoyMetadata.fingerprint(bytes);
            byte[] record = initialized ? readFile(marker, OrganizationManifest.MAX_MARKER_BYTES) : null;
            boolean verified = initialized && !Arrays.equals(OrganizationManifest.INITIALIZATION_V1, record);
            if (verified) {
                var integrity = OrganizationManifest.Integrity.decode(record);
                boolean hasStage = !Files.notExists(work.resolve(OrganizationManifest.STAGED), LinkOption.NOFOLLOW_LINKS);
                if (!digest.equals(integrity.expected(hasStage))) {
                    throw new IOException("Organization manifest digest does not match.");
                }
            }
            var state = OrganizationManifest.decode(bytes, initialized, verified);
            if (state.organization().visibilityEnabled() != protectedCollection) {
                throw new IOException("Visibility marker and organization version do not match.");
            }
            visibilityRequired = protectedCollection;
            rootProtectionInitialized = protectedRoot;
            organizationInitialized = initialized;
            return new OrganizationFiles(state, digest, verified);
        } catch (IOException damaged) {
            throw new OrganizationManifest.RecoveryException(damaged);
        }
    }

    private static boolean matchesProtection(Path path) throws IOException {
        return Arrays.equals(OrganizationManifest.VISIBILITY_MARKER,
                readFile(path, OrganizationManifest.VISIBILITY_MARKER.length));
    }

    private void writeRootProtection() throws IOException {
        stage(root.resolve(OrganizationManifest.COLLECTION_PROTECTION), OrganizationManifest.VISIBILITY_MARKER);
        rootProtectionInitialized = true;
    }

    private void persistOrganization(OrganizationManifest.State state) throws IOException {
        persistOrganization(state, false);
    }

    private void persistOrganization(OrganizationManifest.State state, boolean migrating) throws IOException {
        byte[] bytes = OrganizationManifest.encode(state);
        checkLocations();
        String digest = readOrganizationFiles().digest();
        Path staged = work.resolve(OrganizationManifest.STAGED);
        Path manifest = work.resolve(OrganizationManifest.FILE);
        if (digest == null) {
            byte[] empty = OrganizationManifest.bootstrap();
            Files.deleteIfExists(staged);
            stage(staged, empty);
            atomicMove(staged, manifest);
            digest = ManagedBijoyMetadata.fingerprint(empty);
        }
        // Resolve the previous transaction before changing the presence of its staging file.
        publishOrganizationIntegrity(new OrganizationManifest.Integrity(digest, null));
        Files.deleteIfExists(staged);
        stage(staged, bytes);
        publishOrganizationIntegrity(new OrganizationManifest.Integrity(digest, ManagedBijoyMetadata.fingerprint(bytes)));
        try {
            if (migrating) {
                visibilityRequired = true;
                writeRootProtection();
                stage(work.resolve(OrganizationManifest.VISIBILITY_REQUIRED), OrganizationManifest.VISIBILITY_MARKER);
                afterMove.beforeVisibilityCommit();
            }
            atomicMove(staged, manifest);
        } catch (IOException | RuntimeException failure) {
            if (migrating) { recoveryRequired = true; }
            throw failure;
        }
    }

    private void publishOrganizationIntegrity(OrganizationManifest.Integrity integrity) throws IOException {
        checkLocations();
        Path staged = work.resolve(OrganizationManifest.INTEGRITY_STAGED);
        Files.deleteIfExists(staged);
        stage(staged, integrity.encode());
        atomicMove(staged, work.resolve(OrganizationManifest.INITIALIZED));
        organizationInitialized = true;
    }

    private record OrganizationRecovery(DocumentOrganization organization, ManagedBijoyMetadata.State settings) {}

    private OrganizationRecovery resolveOrganization(OrganizationManifest.State state,
                                                     ManagedBijoyMetadata.State settings) throws IOException {
        for (String name : state.organization().entries().keySet()) { settingsFormat(name); }
        for (String name : state.organization().readerVisible()) { settingsFormat(name); }
        var pending = state.pending();
        if (pending == null) { return new OrganizationRecovery(state.organization(), settings); }
        String from = pending.from(), to = pending.to();
        DocumentFormat format = settingsFormat(from);
        if (settings.pending() != null || (to != null && (settingsFormat(to) != format || collides(from, to)))) {
            throw new IOException("Invalid organization relocation journal.");
        }
        Path source = root.resolve(from);
        Path destination = to == null ? work.resolve("previous") : root.resolve(to);
        boolean before = Files.exists(source, LinkOption.NOFOLLOW_LINKS);
        boolean after = Files.exists(destination, LinkOption.NOFOLLOW_LINKS);
        if (before == after || !pending.fingerprint().equals(ManagedBijoyMetadata.fingerprint(
                readStoredOriginal(before ? source : destination, inputLimit(format, Integer.MAX_VALUE))))) {
            throw new IOException("Interrupted organization relocation does not match the managed original.");
        }
        if (to != null && settings.settings().containsKey(from) && settings.settings().containsKey(to)) {
            throw new IOException("Conflicting Bijoy settings in organization relocation.");
        }
        var selection = before && to != null ? relocateSettings(settings.settings(), to, from)
                : before ? settings.settings() : relocateSettings(settings.settings(), from, to);
        return new OrganizationRecovery(before ? state.organization() : state.organization().relocate(from, to),
                new ManagedBijoyMetadata.State(selection, null));
    }

    private static Map<String, ManagedBijoyMetadata.Selection> relocateSettings(
            Map<String, ManagedBijoyMetadata.Selection> settings, String from, String to) {
        if (!settings.containsKey(from)) { return settings; }
        var updated = new java.util.HashMap<>(settings);
        var selection = updated.remove(from);
        if (to != null) { updated.put(to, selection); }
        return Map.copyOf(updated);
    }

    private void settlePublishedOrganization(SearchEngine.EngineState published) throws IOException {
        var state = readOrganization();
        var settings = readSettings();
        var resolved = resolveOrganization(state, settings);
        if (!resolved.organization().equals(published.organization())
                || !resolved.settings().equals(new ManagedBijoyMetadata.State(publishedSettings, null))) {
            throw changedCollection();
        }
        settleOrganization(state, settings, resolved);
    }

    private void settleOrganization(OrganizationManifest.State disk, ManagedBijoyMetadata.State settings,
                                    OrganizationRecovery resolved) throws IOException {
        if (disk.pending() == null) { return; }
        if (!disk.equals(readOrganization())) { throw new IOException("Organization journal changed."); }
        verifySettings(settings);
        // A second recovery after these settings were written is idempotent.
        if (!settings.equals(resolved.settings())) { persistSettings(resolved.settings()); }
        persistOrganization(new OrganizationManifest.State(resolved.organization(), null));
    }

    private void rebuild(SearchEngine.EngineState legacyInitial) throws IOException {
        var organization = readOrganization();
        var state = readSettings();
        var resolved = resolveOrganization(organization, state);
        for (var entry : resolved.settings().settings().entrySet()) {
            requireSelectionFormat(settingsFormat(entry.getKey()), entry.getValue());
        }
        var pending = state.pending();
        String fingerprint = pending == null ? null : pendingFingerprint(pending);
        // If both hashes match, the same-byte update can be completed safely.
        var settled = pending == null ? resolved.settings() : state.settle(fingerprint.equals(pending.after()));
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
        if (!candidate.names().containsAll(resolved.organization().entries().keySet())
                || !candidate.names().containsAll(resolved.organization().readerVisible())) {
            throw new IOException("Managed organization metadata references a missing document.");
        }
        if (!readOrganization().equals(organization) || !resolveOrganization(organization, state).equals(resolved)) {
            throw new IOException("Managed organization metadata changed during rebuild.");
        }
        candidate = engine.withReaderView(candidate.withOrganization(resolved.organization()));
        // Keep the journal available if validation or worker extraction failed.
        if (pending != null) { persistSettings(settled); }
        settleOrganization(organization, state, resolved);
        var files = readOrganizationFiles();
        if (!files.verified() && files.digest() != null) {
            publishOrganizationIntegrity(new OrganizationManifest.Integrity(files.digest(), null));
        }
        // Upgrade a verified Phase 9E.5 store before making its generation available.
        if (candidate.organization().visibilityEnabled() && !rootProtectionInitialized) { writeRootProtection(); }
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
