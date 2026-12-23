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
        PDF_LEGACY_FONT("PDF contains legacy SutonnyMJ text. Export the source as a Unicode PDF."),
        OCR_UNAVAILABLE("Offline OCR is unavailable. Configure Tesseract 5 and restart the server."),
        OCR_MODELS("Offline OCR requires readable English and Bengali traineddata files."),
        OCR_IMAGE("Invalid image or image content does not match the PNG/JPEG extension."),
        OCR_LIMIT("OCR resource limit exceeded. Use a smaller image or split the PDF."),
        OCR_TIMEOUT("OCR timed out. Use a smaller image or split the PDF."),
        OCR_BUSY("Offline OCR is busy. Wait for the current extraction and retry."),
        OCR_EMPTY("No recognizable text on an OCR page. Supply a clearer scan or searchable PDF."),
        OCR_FAILED("Offline OCR failed. Check the engine and language models, or try a new scan."),
        PARSER_FAILURE("PDF text extraction or resource cleanup failed."),
        INVALID_DOCX("Invalid DOCX package."),
        UNSUPPORTED_DOCX("Unsupported or encrypted DOCX content."),
        DOCX_INPUT_LIMIT("DOCX exceeds the input byte limit."),
        DOCX_ARCHIVE_LIMIT("DOCX exceeds an archive resource limit."),
        DOCX_XML_LIMIT("DOCX exceeds an XML resource limit."),
        DOCX_TEXT_LIMIT("DOCX exceeds the extracted text limit."),
        DOCX_TOKEN_LIMIT("DOCX exceeds the token position limit."),
        DOCX_CANDIDATE_LIMIT("DOCX exceeds the eligible Bijoy group limit."),
        DOCX_NO_MEANINGFUL_TEXT("DOCX contains no meaningful machine-readable text."),
        DOCX_PARSER_FAILURE("DOCX text extraction or resource cleanup failed."),
        DOCX_CONVERSION_FAILURE("Selected DOCX text could not be converted without unresolved characters or sequences."),
        INVALID_DOC("Invalid or unsupported DOC."),
        DOC_INPUT_LIMIT("DOC exceeds the input byte limit."),
        DOC_TEXT_LIMIT("DOC exceeds an extraction resource limit."),
        DOC_CANDIDATE_LIMIT("DOC exceeds the eligible Bijoy group limit."),
        DOC_TOKEN_LIMIT("DOC exceeds the token position limit."),
        DOC_WORKER_TIMEOUT("DOC worker exceeded its time limit."),
        DOC_PARSER_FAILURE("DOC text extraction or resource cleanup failed."),
        DOC_INVALID_CONVERSION_OPTIONS("Unsupported DOC legacy conversion options."),
        DOC_INVALID_CONVERSION_SELECTION("DOC legacy conversion selection is stale or ineligible."),
        DOC_CONVERSION_FAILURE("Selected DOC text contains unresolved characters or sequences.");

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
