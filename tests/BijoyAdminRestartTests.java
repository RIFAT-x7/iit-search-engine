import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

/** Run write and read as separate JVMs using a disposable collection directory. */
final class BijoyAdminRestartTests {
    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[1]);
        byte[] original = Files.readAllBytes(Path.of(args[2]));
        try (var store = DocumentStore.openMixed(root)) {
            if (args[0].equals("write")) {
                try (var session = new BijoyAdminSession(store, null)) {
                    var found = session.discover("genuine.docx", false, new ByteArrayInputStream(original));
                    if (found.groups().size() < 2) { throw new AssertionError("Expected several real groups"); }
                    session.preview(found.id(), List.of(1));
                    session.commit(found.id(), List.of(1));
                }
                Files.writeString(root.resolveSibling("canonical.txt"),
                        store.getSearchEngine().findIndexedContent("genuine.docx").extractedText());
            } else if (args[0].equals("read")) {
                var item = store.getSearchEngine().findIndexedContent("genuine.docx");
                if (item == null || !Arrays.equals(original, item.copyOriginalBytes())
                        || !item.extractedText().equals(Files.readString(root.resolveSibling("canonical.txt")))) {
                    throw new AssertionError("Restart changed original or canonical text");
                }
            } else { throw new IllegalArgumentException("Use write or read"); }
        }
        System.out.println("Genuine DOCX " + args[0] + ": 1 process check passed");
    }
}
