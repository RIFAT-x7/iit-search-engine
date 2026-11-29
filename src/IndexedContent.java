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

    Document document() { return document; }
    DocumentFormat format() { return format; }
    byte[] copyOriginalBytes() { return originalBytes.clone(); }
    String extractedText() { return extractedText; }
}
