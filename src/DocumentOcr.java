import java.io.IOException;

@FunctionalInterface
interface DocumentOcr {
    ExtractedDocument extract(DocumentFormat format, byte[] original) throws IOException;
}
