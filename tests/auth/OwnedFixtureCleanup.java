package auth;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.DosFileAttributeView;
import java.util.Comparator;
import java.util.List;

/** Cleanup only roots created by the calling test using createTempDirectory. */
public final class OwnedFixtureCleanup {
    private OwnedFixtureCleanup() {}

    public static void delete(Path root) throws IOException {
        List<Path> paths;
        try (var walk = Files.walk(root)) {
            paths = walk.sorted(Comparator.reverseOrder()).toList();
        }
        for (Path path : paths) {
            if (!Files.isSymbolicLink(path)) {
                var dos = Files.getFileAttributeView(path, DosFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
                if (dos != null && dos.readAttributes().isReadOnly()) { dos.setReadOnly(false); }
            }
            Files.delete(path);
        }
    }
}
