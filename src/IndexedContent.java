import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Objects;

final class IndexedContent {
    private final Document document;
    private final DocumentFormat format;
    private final byte[] originalBytes;
    private final String extractedText;

    IndexedContent(Document document, DocumentFormat format, byte[] originalBytes, String extractedText) {
        Objects.requireNonNull(document, "document");
        if (document.getId() <= 0) {
            throw new IllegalArgumentException("Document ID must be positive.");
        }
        Objects.requireNonNull(document.getFilename(), "filename");
        // The builder shares its lightweight metadata with the ordered document list.
        this.document = document;
        this.format = Objects.requireNonNull(format, "format");
        this.extractedText = Objects.requireNonNull(extractedText, "extractedText");
        this.originalBytes = Objects.requireNonNull(originalBytes, "originalBytes").clone();
    }

    private IndexedContent(Document document, IndexedContent original) {
        this.document = document;
        this.format = original.format;
        this.extractedText = original.extractedText;
        this.originalBytes = original.originalBytes;
    }

    IndexedContent withDocument(Document next) {
        return new IndexedContent(next, this);
    }

    boolean matchesOriginal(InputStream input, byte[] buffer) throws IOException {
        for (int offset = 0; offset < originalBytes.length;) {
            int count = Math.min(buffer.length, originalBytes.length - offset);
            if (input.readNBytes(buffer, 0, count) != count
                    || !Arrays.equals(originalBytes, offset, offset + count, buffer, 0, count)) { return false; }
            offset += count;
        }
        return input.read() == -1;
    }

    Document document() { return document; }
    DocumentFormat format() { return format; }
    int originalSize() { return originalBytes.length; }
    byte[] copyOriginalBytes() { return originalBytes.clone(); }
    String extractedText() { return extractedText; }
}
