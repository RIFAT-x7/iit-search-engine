import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Objects;
import java.util.List;

final class IndexedContent {
    private final Document document;
    private final DocumentFormat format;
    private final byte[] originalBytes;
    private final String extractedText;
    private final List<String> normalizedTokens;
    private final ExtractedDocument.Source source;

    IndexedContent(Document document, DocumentFormat format, byte[] originalBytes, String extractedText) {
        this(document, format, originalBytes, extractedText, null);
    }

    IndexedContent(Document document, DocumentFormat format, byte[] originalBytes, String extractedText,
                   List<String> normalizedTokens) {
        this(document, format, originalBytes, ExtractedDocument.nativeText(extractedText), normalizedTokens);
    }

    IndexedContent(Document document, DocumentFormat format, byte[] originalBytes, ExtractedDocument extraction,
                   List<String> normalizedTokens) {
        Objects.requireNonNull(document, "document");
        if (document.getId() <= 0) {
            throw new IllegalArgumentException("Document ID must be positive.");
        }
        Objects.requireNonNull(document.getFilename(), "filename");
        // The builder shares its lightweight metadata with the ordered document list.
        this.document = document;
        this.format = Objects.requireNonNull(format, "format");
        this.extractedText = Objects.requireNonNull(extraction.text(), "extractedText");
        this.source = extraction.source();
        this.originalBytes = Objects.requireNonNull(originalBytes, "originalBytes").clone();
        this.normalizedTokens = normalizedTokens == null ? null : List.copyOf(normalizedTokens);
    }

    private IndexedContent(Document document, IndexedContent original) {
        this.document = document;
        this.format = original.format;
        this.extractedText = original.extractedText;
        this.originalBytes = original.originalBytes;
        this.normalizedTokens = original.normalizedTokens;
        this.source = original.source;
    }

    IndexedContent withDocument(Document next) {
        return new IndexedContent(next, this);
    }

    boolean sharesPayload(IndexedContent other) {
        return other != null && originalBytes == other.originalBytes;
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
    List<String> normalizedTokens() { return normalizedTokens; }
    String extractedText() { return extractedText; }
    ExtractedDocument.Source source() { return source; }
}
