import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

final class BijoyAdminSessionTests {
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("bijoy-admin-").toRealPath();
        byte[] original = DocxTextExtractorTests.bijoyManagedFixture("Avwg eB cwo|");
        Path cancelRoot = Files.createTempDirectory("bijoy-cancel-").toRealPath();
        try (var store = DocumentStore.openMixed(cancelRoot); var session = new BijoyAdminSession(store, null)) {
            String first = session.reserveDiscovery();
            var entered = new java.util.concurrent.CountDownLatch(1);
            var release = new java.util.concurrent.CountDownLatch(1);
            var slow = new ByteArrayInputStream(original) {
                @Override public synchronized int read(byte[] bytes, int offset, int length) {
                    entered.countDown();
                    try { if (!release.await(10, java.util.concurrent.TimeUnit.SECONDS)) { throw new AssertionError("Gate timeout"); } }
                    catch (InterruptedException e) { throw new AssertionError(e); }
                    return super.read(bytes, offset, length);
                }
            };
            var pending = new java.util.concurrent.FutureTask<>(() -> session.discover(first, "cancel.docx", false, slow));
            Thread.ofPlatform().daemon().start(pending);
            try {
                if (!entered.await(5, java.util.concurrent.TimeUnit.SECONDS)) { throw new AssertionError("Discovery did not start"); }
                session.cancelDiscovery(first);
                try { session.reserveDiscovery(); throw new AssertionError("Slot released while discovery active"); }
                catch (IllegalStateException expected) { }
            } finally { release.countDown(); }
            try { pending.get(20, java.util.concurrent.TimeUnit.SECONDS); throw new AssertionError("Cancelled discovery published"); }
            catch (java.util.concurrent.ExecutionException expected) {
                if (!(expected.getCause() instanceof java.io.IOException)) { throw expected; }
            }
            String secondId = session.reserveDiscovery();
            try { session.cancelDiscovery(first); throw new AssertionError("Stale cancellation accepted"); }
            catch (IllegalStateException expected) { }
            var found = session.discover(secondId, "next.docx", false, new ByteArrayInputStream(original));
            session.cancelDiscovery(secondId);
            try { session.preview(found.id(), List.of(0)); throw new AssertionError("Cancelled result usable"); }
            catch (IllegalStateException expected) { }
            String thirdId = session.reserveDiscovery();
            session.cancelDiscovery(thirdId);
            try { session.discover(thirdId, "late.docx", false, new ByteArrayInputStream(original)); throw new AssertionError("Late start accepted"); }
            catch (IllegalStateException expected) { }
            if (!store.listDocumentNames().isEmpty()) { throw new AssertionError("Cancellation changed collection"); }
            System.out.println("Discovery cancellation: 7 checks passed");
        }
        try (var store = DocumentStore.openMixed(root); var session = new BijoyAdminSession(store, null)) {
            var found = session.discover("legacy.docx", false, new ByteArrayInputStream(original));
            if (found.groups().isEmpty()) { throw new AssertionError("No discovered groups"); }
            try {
                session.discover("other.docx", false, new ByteArrayInputStream(original));
                throw new AssertionError("Concurrent session allowed");
            } catch (IllegalStateException expected) { }
            var preview = session.preview(found.id(), List.of(0));
            if (preview.size() != 1 || preview.getFirst().original().equals(preview.getFirst().converted())
                    || !store.listDocumentNames().isEmpty()) {
                throw new AssertionError("Preview or isolation failed");
            }
            var selection = new DocxBijoySelection.Selection(DocxBijoySelection.discover(original).binding(),
                    DocxBijoySelection.CONVERTER_VERSION, List.of(0));
            String authoritative = DocxBijoySelection.extract(original, selection);
            String assembled = BijoyAdminSession.reconstructDocxPreview(original, List.of(0), preview);
            BijoyAdminSession.requirePreviewMatch(authoritative, assembled);
            var altered = List.of(new BijoyAdminSession.Group(0, preview.getFirst().original(), "incorrect"));
            try {
                BijoyAdminSession.requirePreviewMatch(authoritative,
                        BijoyAdminSession.reconstructDocxPreview(original, List.of(0), altered));
                throw new AssertionError("Mismatched preview accepted");
            } catch (java.io.IOException expected) { }
            session.commit(found.id(), List.of(0));
            if (!Arrays.equals(original, store.getSearchEngine().getIndexedDocumentBytes("legacy.docx"))) {
                throw new AssertionError("Original changed");
            }
            if (!authoritative.equals(store.getSearchEngine().findIndexedContent("legacy.docx").extractedText())) {
                throw new AssertionError("Preview differs from committed canonical text");
            }
            try {
                session.commit(found.id(), List.of(0));
                throw new AssertionError("Consumed session accepted");
            } catch (IllegalStateException expected) { }
            var replacement = session.discover("legacy.docx", true, new ByteArrayInputStream(original));
            byte[] changed = DocxTextExtractorTests.bijoyManagedFixture("Kjg");
            store.replace("legacy.docx", changed);
            try {
                session.commit(replacement.id(), List.of(0));
                throw new AssertionError("Stale replacement accepted");
            } catch (IllegalStateException expected) { }
            if (!Arrays.equals(changed, store.getSearchEngine().getIndexedDocumentBytes("legacy.docx"))) {
                throw new AssertionError("Stale replacement changed target");
            }
            var sameBytes = session.discover("legacy.docx", true, new ByteArrayInputStream(original));
            store.replace("legacy.docx", changed);
            try {
                session.commit(sameBytes.id(), List.of(0));
                throw new AssertionError("Same-byte intervening update accepted");
            } catch (IllegalStateException expected) { }
            var next = session.discover("other.docx", false, new ByteArrayInputStream(original));
            session.cancel(next.id());
            var current = session.discover("current.docx", false, new ByteArrayInputStream(original));
            try {
                session.previewCanonical(next.id(), List.of(0));
                throw new AssertionError("Superseded session accepted");
            } catch (IllegalStateException expected) { }
            session.cancel(current.id());
            System.out.println("Bijoy session: 8 checks passed");
        }
        Path second = Files.createTempDirectory("bijoy-admin-expiry-").toRealPath();
        var time = new java.util.concurrent.atomic.AtomicLong();
        try (var store = DocumentStore.openMixed(second); var session = new BijoyAdminSession(store, null, time::get)) {
            var found = session.discover("legacy.docx", false, new ByteArrayInputStream(original));
            time.set(java.util.concurrent.TimeUnit.MINUTES.toNanos(5));
            try {
                session.previewCanonical(found.id(), List.of(0));
                throw new AssertionError("Expired session accepted");
            } catch (IllegalStateException expected) { }
            System.out.println("Bijoy session expiry: 1 check passed");
        }
        Path third = Files.createTempDirectory("bijoy-admin-concurrency-").toRealPath();
        try (var store = DocumentStore.openMixed(third); var session = new BijoyAdminSession(store, null)) {
            var entered = new java.util.concurrent.CountDownLatch(1);
            var release = new java.util.concurrent.CountDownLatch(1);
            var slow = new ByteArrayInputStream(original) {
                @Override public synchronized int read(byte[] bytes, int offset, int length) {
                    entered.countDown();
                    try {
                        if (!release.await(10, java.util.concurrent.TimeUnit.SECONDS)) { throw new AssertionError("Gate timeout"); }
                    } catch (InterruptedException e) { throw new AssertionError(e); }
                    return super.read(bytes, offset, length);
                }
            };
            var pending = new java.util.concurrent.FutureTask<>(() -> session.discover("first.docx", false, slow));
            Thread.ofPlatform().daemon().start(pending);
            try {
                if (!entered.await(5, java.util.concurrent.TimeUnit.SECONDS)) { throw new AssertionError("No upload read"); }
                try {
                    session.discover("second.docx", false, new ByteArrayInputStream(original));
                    throw new AssertionError("Concurrent upload accepted");
                } catch (IllegalStateException expected) { }
                try {
                    session.close();
                    throw new AssertionError("Close succeeded during active staging");
                } catch (java.io.IOException expected) { }
            } finally { release.countDown(); }
            try {
                pending.get(20, java.util.concurrent.TimeUnit.SECONDS);
                throw new AssertionError("Closed session published discovery");
            } catch (java.util.concurrent.ExecutionException expected) {
                if (!(expected.getCause() instanceof java.io.IOException)) { throw expected; }
            }
            System.out.println("Bijoy in-flight reservation and close: 2 checks passed");
        }
        Path fourth = Files.createTempDirectory("bijoy-admin-preview-").toRealPath();
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        Runnable gate = () -> {
            entered.countDown();
            try {
                if (!release.await(10, java.util.concurrent.TimeUnit.SECONDS)) { throw new AssertionError("Preview gate timeout"); }
            } catch (InterruptedException e) { throw new AssertionError(e); }
        };
        try (var store = DocumentStore.openMixed(fourth); var session = new BijoyAdminSession(store, null, () -> 0, gate)) {
            var found = session.discover("preview.docx", false, new ByteArrayInputStream(original));
            var pending = new java.util.concurrent.FutureTask<>(() -> session.previewCanonical(found.id(), List.of(0)));
            Thread.ofPlatform().daemon().start(pending);
            try {
                if (!entered.await(15, java.util.concurrent.TimeUnit.SECONDS)) { throw new AssertionError("Preview did not reach gate"); }
                try {
                    session.discover("other.docx", false, new ByteArrayInputStream(original));
                    throw new AssertionError("Concurrent upload during preview accepted");
                } catch (IllegalStateException expected) { }
                session.cancel(found.id());
            } finally { release.countDown(); }
            try {
                pending.get(10, java.util.concurrent.TimeUnit.SECONDS);
                throw new AssertionError("Cancelled canonical preview returned text");
            } catch (java.util.concurrent.ExecutionException expected) {
                if (!(expected.getCause() instanceof IllegalStateException)) { throw expected; }
            }
            System.out.println("Bijoy in-flight preview: 2 checks passed");
        }
        if (args.length == 6) {
            byte[] doc = Files.readAllBytes(Path.of(args[5]));
            Path base = Files.createTempDirectory("bijoy-admin-doc-").toRealPath();
            Path stage = Files.createDirectory(base.resolve("stage"));
            try (var worker = new LegacyDocAdapter(Path.of(args[0]), stage, Path.of(args[1]),
                    Long.parseLong(args[2]), args[3], args[4]);
                 var store = DocumentStore.openRestrictedDoc(base.resolve("collection"), 1_048_576, worker);
                 var session = new BijoyAdminSession(store, worker)) {
                var found = session.discover("legacy.doc", false, new ByteArrayInputStream(doc));
                if (found.groups().size() < 2) { throw new AssertionError("Expected multiple genuine groups"); }
                var preview = session.preview(found.id(), List.of(1));
                String canonical = session.previewCanonical(found.id(), List.of(1));
                var all = java.util.stream.IntStream.range(0, found.groups().size()).boxed().toList();
                String full = session.previewCanonical(found.id(), all);
                if (full.equals(canonical) || !full.contains("সর্বোচ্চ")) {
                    throw new AssertionError("Full genuine DOC preview did not convert all groups");
                }
                if (preview.size() != 1 || !store.listDocumentNames().isEmpty()) { throw new AssertionError("DOC preview"); }
                session.commit(found.id(), List.of(1));
                if (!Arrays.equals(doc, store.getSearchEngine().getIndexedDocumentBytes("legacy.doc"))
                        || !canonical.equals(store.getSearchEngine().findIndexedContent("legacy.doc").extractedText())) {
                    throw new AssertionError("DOC bytes changed or canonical preview differs");
                }
                System.out.println("Genuine DOC preview and partial selection: 4 checks passed");
            }
        }
    }
}
