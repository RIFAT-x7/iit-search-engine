import edu.du.iit.spl1.bijoy.LegacyEncoding;
import edu.du.iit.spl1.bijoy.SutonnyMjConverter;
import edu.du.iit.spl1.docworker.protocol.BijoyRequest;
import java.io.IOException;
import java.io.InputStream;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** One bounded upload, reserved before its request body is read. */
final class BijoyAdminSession implements AutoCloseable {
    private static final long LIFETIME = TimeUnit.MINUTES.toNanos(5);
    private final DocumentStore store;
    private final LegacyDocAdapter worker;
    private final java.util.function.LongSupplier clock;
    private final Runnable previewHook;
    private Session session;
    private boolean busy;
    private boolean closed;
    private boolean cancelled;
    private String discoveryId;
    private boolean discoveryStarted;
    private final java.util.concurrent.ScheduledThreadPoolExecutor expiry =
            new java.util.concurrent.ScheduledThreadPoolExecutor(1, r -> {
                Thread thread = new Thread(r, "bijoy-session-expiry");
                thread.setDaemon(true);
                return thread;
            });
    private java.util.concurrent.ScheduledFuture<?> expiration;
    private String reviewOwner;

    record Group(int id, String original, String converted) {}
    record Discovery(String id, String format, List<String> groups) {}
    private record Session(String id, String operationId, String name, boolean replace,
                           java.lang.ref.WeakReference<SearchEngine.EngineState> previousGeneration,
                           DocumentFormat format, byte[] bytes,
                           String binding, List<String> groups, List<BijoyRequest.Group> ranges, long expires) {}

    BijoyAdminSession(DocumentStore store, LegacyDocAdapter worker) {
        this(store, worker, System::nanoTime);
    }

    BijoyAdminSession(DocumentStore store, LegacyDocAdapter worker, java.util.function.LongSupplier clock) {
        this(store, worker, clock, () -> {});
    }

    BijoyAdminSession(DocumentStore store, LegacyDocAdapter worker, java.util.function.LongSupplier clock,
                      Runnable previewHook) {
        this.store = store;
        this.worker = worker;
        this.clock = clock;
        this.previewHook = previewHook;
        expiry.setRemoveOnCancelPolicy(true);
    }

    private synchronized void reserve() {
        if (closed || busy) { throw new IllegalStateException("Session unavailable"); }
        if (session != null && clock.getAsLong() - session.expires() >= 0) { clearSession(); }
        if (session != null) { throw new IllegalStateException("Session already exists"); }
        busy = true;
    }

    synchronized String reserveDiscovery() {
        return reserveDiscovery(null);
    }

    synchronized String reserveDiscovery(String owner) {
        reserve();
        reviewOwner = owner;
        byte[] token = new byte[32];
        new SecureRandom().nextBytes(token);
        discoveryId = HexFormat.of().formatHex(token);
        discoveryStarted = false;
        String id = discoveryId;
        expiration = expiry.schedule(() -> expireDiscovery(id), LIFETIME, TimeUnit.NANOSECONDS);
        return id;
    }

    synchronized void requireOwner(String id, String owner) {
        boolean current = id.equals(discoveryId) || session != null && (id.equals(session.id()) || id.equals(session.operationId()));
        if (!current || !java.util.Objects.equals(reviewOwner, owner)) {
            throw new IllegalStateException("Review unavailable");
        }
    }

    private synchronized void expireDiscovery(String id) {
        if (id.equals(discoveryId)) {
            cancelled = true;
            if (!discoveryStarted) { discoveryId = null; release(); }
        }
    }

    synchronized void cancelDiscovery(String id) {
        if (session != null && id.equals(session.operationId())) {
            if (busy) { cancelled = true; }
            else { clearSession(); }
            return;
        }
        if (!id.equals(discoveryId)) { throw new IllegalStateException("Discovery unavailable"); }
        cancelled = true;
        if (!discoveryStarted) { discoveryId = null; release(); }
    }

    synchronized Session claim(String id, boolean consume) {
        if (closed || busy || session == null || clock.getAsLong() - session.expires() >= 0) {
            if (!busy) { clearSession(); }
            throw new IllegalStateException("Session expired or unavailable");
        }
        if (!session.id().equals(id)) { throw new IllegalStateException("Unknown session"); }
        busy = true;
        Session selected = session;
        if (consume) { clearSession(); }
        return selected;
    }

    private synchronized void release() {
        busy = false;
        if (discoveryId != null && expiration != null) { expiration.cancel(false); expiration = null; }
        discoveryId = null;
        discoveryStarted = false;
        if (closed || cancelled || session != null && clock.getAsLong() - session.expires() >= 0) { clearSession(); }
        if (session == null) { reviewOwner = null; }
        cancelled = false;
        notifyAll();
    }

    Discovery discover(String name, boolean replace, InputStream input) throws IOException {
        String id = reserveDiscovery();
        return discover(id, name, replace, input);
    }

    Discovery discover(String operationId, String name, boolean replace, InputStream input) throws IOException {
        synchronized (this) {
            if (closed || cancelled || !operationId.equals(discoveryId) || discoveryStarted) {
                throw new IllegalStateException("Discovery unavailable");
            }
            discoveryStarted = true;
        }
        try {
            DocumentFormat format = store.validateFilename(name);
            if (format != DocumentFormat.DOC && format != DocumentFormat.DOCX) {
                throw new IllegalArgumentException("Word document required");
            }
            java.lang.ref.WeakReference<SearchEngine.EngineState> previousGeneration = null;
            if (replace) {
                synchronized (store) {
                    byte[] previous = store.getSearchEngine().getIndexedDocumentBytes(name);
                    if (previous == null) { throw new IllegalArgumentException("Replacement target missing"); }
                    previousGeneration = new java.lang.ref.WeakReference<>(store.getSearchEngine().snapshot());
                }
            }
            if (!replace) { store.requireAvailableName(name); }
            int limit = store.maxDocumentBytes(format);
            byte[] bytes = input.readNBytes(limit + 1);
            if (bytes.length == 0 || bytes.length > limit) {
                throw new IllegalArgumentException("Document size invalid");
            }
            String binding;
            List<String> groups;
            List<BijoyRequest.Group> ranges;
            if (format == DocumentFormat.DOCX) {
                var found = DocxBijoySelection.discover(bytes);
                binding = found.binding();
                groups = found.groups();
                ranges = List.of();
            } else {
                if (worker == null) { throw new IOException("DOC worker unavailable"); }
                var found = worker.discoverBijoy(bytes);
                String original = worker.extract(bytes);
                binding = found.binding();
                ranges = found.groups();
                var collected = new ArrayList<String>();
                for (var range : ranges) {
                    if (range.end() > original.length()) { throw new IOException("Invalid discovery bounds"); }
                    collected.add(original.substring(range.start(), range.end()));
                }
                groups = List.copyOf(collected);
            }
            byte[] token = new byte[32];
            new SecureRandom().nextBytes(token);
            String id = HexFormat.of().formatHex(token);
            synchronized (this) {
                if (closed || cancelled) { throw new IOException("Discovery cancelled"); }
                if (expiration != null) { expiration.cancel(false); expiration = null; }
                discoveryId = null;
                session = new Session(id, operationId, name, replace, previousGeneration, format, bytes, binding, groups, ranges,
                        clock.getAsLong() + LIFETIME);
                expiration = expiry.schedule(() -> expire(id), LIFETIME, TimeUnit.NANOSECONDS);
            }
            return new Discovery(id, format.name(), groups);
        } finally { release(); }
    }

    List<Group> preview(String id, List<Integer> selected) throws IOException {
        return preview(id, selected, false).groups();
    }

    String previewCanonical(String id, List<Integer> selected) throws IOException {
        return preview(id, selected, true).text();
    }

    private record Preview(String text, List<Group> groups) {}

    private Preview preview(String id, List<Integer> selected, boolean canonicalOnly) throws IOException {
        Session value = claim(id, false);
        try {
            previewHook.run();
            if (!canonicalOnly || !selected.isEmpty()) { validate(value, selected); }
            String authoritative = extractPreview(value, selected);
            List<Group> groups = canonicalOnly ? List.of() : verifyGroupPreview(value, selected, authoritative);
            synchronized (this) {
                if (closed || cancelled || clock.getAsLong() - value.expires() >= 0) {
                    throw new IllegalStateException("Session expired or cancelled");
                }
            }
            return new Preview(authoritative, groups);
        } finally { release(); }
    }

    private String extractPreview(Session value, List<Integer> selected) throws IOException {
        if (value.format() == DocumentFormat.DOCX) {
            return selected.isEmpty() ? DocxTextExtractor.extract(value.bytes())
                    : DocxBijoySelection.extract(value.bytes(), new DocxBijoySelection.Selection(value.binding(),
                            DocxBijoySelection.CONVERTER_VERSION, selected));
        }
        return selected.isEmpty() ? worker.extract(value.bytes())
                : worker.extractBijoy(value.bytes(), docSelection(value, selected));
    }

    private List<Group> verifyGroupPreview(Session value, List<Integer> selected, String authoritative)
            throws IOException {
        var result = new ArrayList<Group>();
        var converter = new SutonnyMjConverter();
        for (int index : selected) {
            String original = value.groups().get(index);
            var converted = converter.convert(original, 0, original.length(), LegacyEncoding.BIJOY_2000);
            if (!converted.issues().isEmpty()) { throw new IOException("Conversion unresolved"); }
            result.add(new Group(index, original, converted.text()));
        }
        String reconstructed;
        if (value.format() == DocumentFormat.DOC) {
            String original = worker.extract(value.bytes());
            var text = new StringBuilder();
            int offset = 0;
            for (var group : result) {
                var range = value.ranges().get(group.id());
                text.append(original, offset, range.start()).append(group.converted());
                offset = range.end();
            }
            reconstructed = text.append(original, offset, original.length()).toString();
        } else {
            reconstructed = reconstructDocxPreview(value.bytes(), selected, result);
        }
        requirePreviewMatch(authoritative, reconstructed);
        return List.copyOf(result);
    }

    static void requirePreviewMatch(String authoritative, String reconstructed) throws IOException {
        if (!authoritative.equals(reconstructed)) { throw new IOException("Preview could not be verified"); }
    }

    static String reconstructDocxPreview(byte[] document, List<Integer> selected, List<Group> preview)
            throws IOException {
        int[] groupIndex = {0};
        int[] previewIndex = {0};
        var conversion = new DocxTextExtractor.LegacyConversion(LegacyEncoding.BIJOY_2000,
                (text, start, end, variant) -> {
                    int index = previewIndex[0]++;
                    if (index >= preview.size() || !preview.get(index).original().equals(text.substring(start, end))
                            || preview.get(index).id() != selected.get(index)) {
                        throw new IllegalArgumentException("Preview group differs from extraction");
                    }
                    return new edu.du.iit.spl1.bijoy.ConversionResult(preview.get(index).converted(),
                            SutonnyMjConverter.MAPPING_VERSION, List.of());
                }, group -> java.util.Collections.binarySearch(selected, groupIndex[0]++) >= 0);
        String reconstructed = DocxTextExtractor.extract(document, conversion);
        if (previewIndex[0] != selected.size() || preview.size() != selected.size()) {
            throw new IOException("Preview groups incomplete");
        }
        return reconstructed;
    }

    void commit(String id, List<Integer> selected) throws IOException {
        Session value = claim(id, true);
        try {
            synchronized (store) {
                if (value.replace() && value.previousGeneration().get() != store.getSearchEngine().snapshot()) {
                    throw new IllegalStateException("Collection changed after discovery");
                }
                commitSelected(value, selected);
            }
        } finally { release(); }
    }

    private void commitSelected(Session value, List<Integer> selected) throws IOException {
        if (selected.isEmpty()) {
            if (value.replace()) { store.replace(value.name(), value.bytes()); }
            else { store.add(value.name(), value.bytes()); }
            return;
        }
        validate(value, selected);
        if (value.format() == DocumentFormat.DOCX) {
            var selection = new DocxBijoySelection.Selection(value.binding(),
                    DocxBijoySelection.CONVERTER_VERSION, selected);
            if (value.replace()) { store.replaceBijoyDocx(value.name(), value.bytes(), selection); }
            else { store.addBijoyDocx(value.name(), value.bytes(), selection); }
        } else {
            var selection = docSelection(value, selected);
            if (value.replace()) { store.replaceBijoyDoc(value.name(), value.bytes(), selection); }
            else { store.addBijoyDoc(value.name(), value.bytes(), selection); }
        }
    }

    private static void validate(Session value, List<Integer> selected) {
        int limit = value.format() == DocumentFormat.DOCX ? DocxBijoySelection.MAX_GROUPS : BijoyRequest.MAX_GROUPS;
        if (selected.isEmpty() || selected.size() > limit) { throw new IllegalArgumentException("Invalid selection size"); }
        int previous = -1;
        for (int index : selected) {
            if (index <= previous || index >= value.groups().size()) { throw new IllegalArgumentException("Invalid group"); }
            previous = index;
        }
    }

    private static BijoyRequest.Selection docSelection(Session value, List<Integer> selected) {
        return new BijoyRequest.Selection(value.binding(), selected.stream().map(value.ranges()::get).toList());
    }

    synchronized void cancel(String id) {
        if (session == null || !session.id().equals(id) || clock.getAsLong() - session.expires() >= 0) {
            if (!busy && session != null && clock.getAsLong() - session.expires() >= 0) { clearSession(); }
            throw new IllegalStateException("Session unavailable");
        }
        if (busy) { cancelled = true; }
        else { clearSession(); }
    }

    private synchronized void expire(String id) {
        if (session != null && session.id().equals(id)) {
            if (busy) { cancelled = true; }
            else { clearSession(); }
        }
    }

    private void clearSession() {
        session = null;
        reviewOwner = null;
        if (expiration != null) { expiration.cancel(false); expiration = null; }
    }

    @Override public synchronized void close() throws IOException {
        closed = true;
        expiry.shutdownNow();
        if (discoveryId != null && !discoveryStarted) { release(); }
        long stop = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (busy && stop - System.nanoTime() > 0) {
            try { TimeUnit.NANOSECONDS.timedWait(this, Math.max(1, stop - System.nanoTime())); }
            catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted while waiting for session cleanup", interrupted);
            }
        }
        if (busy) { throw new IOException("An active session still owns its resources"); }
        clearSession();
    }
}
