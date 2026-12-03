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
import java.util.Objects;
import java.util.Set;

/**
 * One exclusively owned managed collection. Keep its directory private to this
 * store while open; the file lock coordinates cooperating stores, not arbitrary
 * filesystem writers. Use reload() to reconcile intentional offline changes.
 *
 * Visible originals are the restart source of truth. Atomic moves require a
 * supporting filesystem. This is not a crash-atomic disk-and-memory transaction:
 * an interrupted, unacknowledged change may survive and be loaded on reopening.
 * Staging and backup files remain private until the next mutation reclaims them.
 * Invalid names/content raise IllegalArgumentException; storage, existence and
 * recovery failures raise IOException. No operation accepts a caller-supplied path.
 */
public final class DocumentStore implements AutoCloseable {
    /** Default per-document limit, also checked when opening or reloading files. */
    public static final int DEFAULT_MAX_DOCUMENT_BYTES = 1024 * 1024;
    // Mirror the DOCX extractor's private input cap.
    private static final int MAX_DOCX_INPUT_BYTES = 1_048_576;
    private static final int MAX_MIXED_DOCUMENTS = 100;
    private static final int MAX_MIXED_BYTES = 33_554_432;
    private static final int MAX_MIXED_TEXT_UNITS = 2_000_000;
    private static final int MAX_MIXED_POSITIONS = 500_000;
    private static final String WORK_DIRECTORY = ".iit-store";
    private static final Set<String> WORK_FILES = Set.of("lock", "next", "previous");
    private final Path root;
    private final Path work;
    private final int maxDocumentBytes;
    private final Admission admission;
    private final AfterMove afterMove;
    private final SearchEngine engine = new SearchEngine(true);
    private final Object rootKey;
    private final Object workKey;
    private FileChannel lockChannel;
    private FileLock collectionLock;
    private Object lockKey;
    private volatile boolean closed;
    private volatile boolean recoveryRequired;

    enum Admission {
        TXT_ONLY, MIXED;

        DocumentFormat format(String name) {
            String extension = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
            if (this == TXT_ONLY && !extension.equals("txt")) {
                throw new IllegalArgumentException("A safe .txt filename is required.");
            }
            return switch (extension) {
                case "txt" -> DocumentFormat.TXT;
                case "pdf" -> DocumentFormat.PDF;
                case "docx" -> DocumentFormat.DOCX;
                default -> throw new IllegalArgumentException("Unsupported managed document extension.");
            };
        }
    }

    @FunctionalInterface
    interface AfterMove {
        // Package-local seam for deterministic filesystem interference tests.
        void verify() throws IOException;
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
        return openMixed(directory, DEFAULT_MAX_DOCUMENT_BYTES);
    }

    public static DocumentStore openMixed(Path directory, int maxDocumentBytes) throws IOException {
        return new DocumentStore(directory, maxDocumentBytes, Admission.MIXED, () -> {});
    }

    DocumentStore(Path directory, int maxDocumentBytes, Admission admission, AfterMove afterMove)
            throws IOException {
        if (directory == null || maxDocumentBytes < 1) {
            throw new IllegalArgumentException("A directory and positive document size limit are required.");
        }
        this.maxDocumentBytes = maxDocumentBytes;
        this.admission = Objects.requireNonNull(admission);
        this.afterMove = Objects.requireNonNull(afterMove);
        root = directory.toAbsolutePath().normalize();
        checkDirectories(root.getParent());
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) { Files.createDirectory(root); }
        checkDirectories(root);
        rootKey = attributes(root).fileKey();
        work = root.resolve(WORK_DIRECTORY);
        // Reject an unsuitable collection before creating private bookkeeping.
        SearchEngine.EngineState initial = prepareVisible();
        if (!Files.exists(work, LinkOption.NOFOLLOW_LINKS)) { Files.createDirectory(work); }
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
            verifyVisible(initial);
            engine.publish(initial);
        } catch (IOException | RuntimeException failure) {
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

    boolean admitsMixedFormats() { return admission == Admission.MIXED; }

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
        change(filename, format, readInput(content, format, null), Operation.ADD);
    }

    public synchronized void replace(String filename, byte[] content) throws IOException {
        replace(filename, byteInput(content));
    }

    /** The caller owns the stream; at most limit+1 bytes are consumed. */
    public synchronized void replace(String filename, InputStream content) throws IOException {
        ensureUsable();
        DocumentFormat format = validateFilename(filename);
        change(filename, format, readInput(content, format, filename), Operation.REPLACE);
    }

    public synchronized void delete(String filename) throws IOException {
        ensureUsable();
        DocumentFormat format = validateFilename(filename);
        change(filename, format, null, Operation.DELETE);
    }

    /** Validates the whole collection before rebuilding; failed builds keep the old snapshot. */
    public synchronized void reload() throws IOException {
        ensureOpen();
        checkLocations();
        SearchEngine.EngineState candidate = prepareVisible();
        verifyVisible(candidate);
        engine.publish(candidate);
        recoveryRequired = false;
    }

    private enum Operation { ADD, REPLACE, DELETE }

    private void change(String filename, DocumentFormat format, byte[] content, Operation operation)
            throws IOException {
        String text = content == null ? null : extract(format, content);
        SearchEngine.EngineState published = engine.snapshot();
        verifyVisible(published);
        IndexedContent old = published.find(filename);
        if (operation == Operation.ADD) {
            for (String name : published.names()) {
                if (collides(name, filename)) { throw new FileAlreadyExistsException(filename); }
            }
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
                    preparation.add(name, unchanged.format(), unchanged.copyOriginalBytes(), unchanged.extractedText());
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
        checkLocations();
        // Leftovers are never replayed. Retain at most these two files so no
        // fallible cleanup is needed after publication.
        clearWorkFiles();
        if (content != null) { stage(next, content); }
        if (operation == Operation.REPLACE) { stage(previous, oldBytes); }
        checkLocations();
        requireBytes(target, oldBytes);

        try {
            if (operation == Operation.DELETE) { atomicMove(target, previous); }
            else { atomicMove(next, target); }
            afterMove.verify();
            verifyVisible(candidate);
        } catch (IOException | RuntimeException failure) {
            rollback(target, previous, oldBytes, content, published, failure);
        }
        engine.publish(candidate);
    }

    private void rollback(Path target, Path previous, byte[] oldBytes, byte[] content,
                          SearchEngine.EngineState published, Exception failure) throws IOException {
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
            verifyVisible(published);
        } catch (IOException | RuntimeException rollback) {
            recoveryRequired = true;
            IOException problem = new IOException(
                    "Document update failed and rollback failed; repair the collection and call reload().", failure);
            problem.addSuppressed(rollback);
            throw problem;
        }
        throw new IOException("Document update failed; previous disk content and index were preserved.", failure);
    }

    private SearchEngine.EngineState prepareVisible() throws IOException {
        List<String> names = visibleNames();
        Collections.sort(names);
        Preparation preparation = new Preparation(names.size());
        for (String name : names) {
            DocumentFormat format = admission.format(name);
            byte[] bytes = readStoredOriginal(root.resolve(name), inputLimit(format, preparation.remainingBytes()));
            String text;
            try { text = extract(format, bytes); }
            catch (IllegalArgumentException invalid) {
                throw new IOException("Managed collection contains an invalid document.", invalid);
            }
            preparation.add(name, format, bytes, text);
        }
        return preparation.finish();
    }

    private final class Preparation {
        private final SearchEngine.Candidate candidate = engine.new Candidate();
        private long originalBytes;
        private long textUnits;
        private int remainingPositions = MAX_MIXED_POSITIONS;

        Preparation(int size) throws IOException {
            if (admission == Admission.MIXED && size > MAX_MIXED_DOCUMENTS) {
                throw new CollectionLimitException("Managed collection exceeds the document count limit.");
            }
        }

        int remainingBytes() {
            return admission == Admission.MIXED ? (int) (MAX_MIXED_BYTES - originalBytes) : Integer.MAX_VALUE;
        }

        void add(String name, DocumentFormat format, byte[] bytes, String text) throws IOException {
            if (admission == Admission.MIXED) {
                if (bytes.length > remainingBytes()) { throw collectionByteLimit(); }
                originalBytes += bytes.length;
                textUnits += text.length();
                if (textUnits > MAX_MIXED_TEXT_UNITS) {
                    throw new CollectionLimitException("Managed collection exceeds the canonical text limit.");
                }
                remainingPositions -= candidate.add(name, format, bytes, text, remainingPositions);
            } else {
                candidate.add(name, format, bytes, text, Integer.MAX_VALUE);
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
                if (admission == Admission.MIXED && names.size() > MAX_MIXED_DOCUMENTS) {
                    throw new CollectionLimitException("Managed collection exceeds the document count limit.");
                }
            }
        }
        return names;
    }

    private void verifyVisible(SearchEngine.EngineState expected) throws IOException {
        checkLocations();
        List<String> names;
        try { names = visibleNames(); }
        catch (CollectionLimitException drift) {
            throw new IOException("Collection changed outside DocumentStore; call reload().", drift);
        }
        if (!expected.names().equals(new HashSet<>(names))) {
            throw new IOException("Collection changed outside DocumentStore; call reload().");
        }
        for (String name : names) {
            IndexedContent content = expected.find(name);
            if (!content.hasOriginalBytes(readMatchingSize(root.resolve(name), content.originalSize()))) {
                throw new IOException("Collection changed outside DocumentStore; call reload().");
            }
        }
        checkLocations();
    }

    private InputStream byteInput(byte[] bytes) {
        if (bytes == null || bytes.length > maxDocumentBytes) {
            throw new IllegalArgumentException("Document is missing or exceeds the byte limit.");
        }
        return new ByteArrayInputStream(bytes);
    }

    private enum LimitKind { DOCUMENT, PDF, DOCX, COLLECTION }

    private record InputLimit(int bytes, LimitKind kind) {
        void reject(boolean stored) throws IOException {
            switch (kind) {
                case PDF -> throw new DocumentExtractionException(DocumentExtractionException.Reason.INPUT_LIMIT);
                case DOCX -> throw new DocumentExtractionException(DocumentExtractionException.Reason.DOCX_INPUT_LIMIT);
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
            case TXT -> maxDocumentBytes;
            case PDF -> PdfTextExtractor.MAX_INPUT_BYTES;
            case DOCX -> MAX_DOCX_INPUT_BYTES;
        };
        if (remainingBytes < Math.min(maxDocumentBytes, parserLimit)) {
            return new InputLimit(remainingBytes, LimitKind.COLLECTION);
        }
        if (parserLimit < maxDocumentBytes) {
            return new InputLimit(parserLimit, format == DocumentFormat.PDF ? LimitKind.PDF : LimitKind.DOCX);
        }
        return new InputLimit(maxDocumentBytes, LimitKind.DOCUMENT);
    }

    private byte[] readInput(InputStream input, DocumentFormat format, String replacedName) throws IOException {
        if (input == null) { throw new IllegalArgumentException("Document content is required."); }
        int remainingBytes = Integer.MAX_VALUE;
        if (admission == Admission.MIXED) {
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

    private static String extract(DocumentFormat format, byte[] bytes) throws DocumentExtractionException {
        return switch (format) {
            case TXT -> decodeText(bytes);
            case PDF -> PdfTextExtractor.extract(bytes);
            case DOCX -> DocxTextExtractor.extract(bytes);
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
