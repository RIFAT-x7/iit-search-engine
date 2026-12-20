import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;

/** Process-level test using the approved ordinary binary DOC fixture. */
public final class RestrictedManagedDocTests {
    public static void main(String[] args) throws Exception {
        Path base = Files.createTempDirectory("restricted-doc-");
        byte[] original = Files.readAllBytes(Path.of(args[4]));
        Path collection = Files.createDirectory(base.resolve("collection"));
        Path stage = Files.createDirectory(base.resolve("worker-stage"));
        try {
            try (var store = DocumentStore.openMixed(collection)) {
                reject(IllegalArgumentException.class, () -> store.add("notice.doc", original));
            }
            try (var worker = adapter(args, stage)) {
                try (var store = DocumentStore.openRestrictedDoc(collection, 1_048_576, worker)) {
                    store.add("notice.doc", original);
                    verify(store, original);
                    reject(DocumentExtractionException.class, () -> store.replace("notice.doc", new byte[]{1, 2, 3}));
                    verify(store, original);
                    store.reload();
                    verify(store, original);
                }
                try (var store = DocumentStore.openRestrictedDoc(collection, 1_048_576, worker)) {
                    verify(store, original);
                }
                reject(IOException.class, () -> DocumentStore.openMixed(collection));
                try (var store = DocumentStore.openRestrictedDoc(collection, 1_048_576, worker)) {
                    worker.close();
                    reject(IOException.class, store::reload);
                    verify(store, original);
                    reject(IOException.class, () -> store.replace("notice.doc", original));
                    verify(store, original);
                }
            }
            reject(IOException.class, () -> DocumentStore.openMixed(collection));
            if (!Arrays.equals(original, Files.readAllBytes(collection.resolve("notice.doc")))) throw new AssertionError();
            System.out.println("Restricted DOC: 8 process-level checks passed");
        } finally {
            try (var paths = Files.walk(base)) {
                for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
            }
        }
    }

    private static LegacyDocAdapter adapter(String[] args, Path staging) throws IOException {
        return new LegacyDocAdapter(Path.of(args[0]), staging, Path.of(args[1]), Long.parseLong(args[2]),
                args[3], args[5]);
    }

    private static void verify(DocumentStore store, byte[] bytes) throws IOException {
        IndexedContent content = store.getSearchEngine().findIndexedContent("notice.doc");
        if (!Arrays.equals(content.copyOriginalBytes(), bytes) || !content.extractedText().contains("বাংলা")
                || store.getSearchEngine().search("বাংলা").size() != 1
                || !store.listDocumentNames().equals(java.util.List.of("notice.doc"))) throw new AssertionError();
    }

    private static void reject(Class<? extends Throwable> type, Action action) throws Exception {
        try { action.run(); }
        catch (Throwable failure) { if (type.isInstance(failure)) return; throw failure; }
        throw new AssertionError("Expected " + type.getSimpleName());
    }
    private interface Action { void run() throws Exception; }
}
