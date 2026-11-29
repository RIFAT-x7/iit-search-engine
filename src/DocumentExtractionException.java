import java.io.IOException;

final class DocumentExtractionException extends IOException {
    enum Reason {
        INVALID_PDF("Invalid or unsupported PDF."),
        ENCRYPTED_OR_RESTRICTED("Encrypted or restricted PDF."),
        INPUT_LIMIT("PDF exceeds the input byte limit."),
        PAGE_LIMIT("PDF exceeds the page limit."),
        TEXT_LIMIT("PDF exceeds the extracted text limit."),
        TOKEN_LIMIT("PDF exceeds the token position limit."),
        NO_MEANINGFUL_TEXT("PDF contains no meaningful machine-readable text."),
        PARSER_FAILURE("PDF text extraction or resource cleanup failed.");

        private final String message;

        Reason(String message) { this.message = message; }
    }

    private final Reason reason;

    DocumentExtractionException(Reason reason) {
        super(reason.message);
        this.reason = reason;
    }

    Reason reason() { return reason; }
}
