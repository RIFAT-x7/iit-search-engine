enum DocumentFormat {
    TXT("text/plain; charset=utf-8"),
    PDF("application/pdf"),
    DOCX("application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
    DOC("application/msword");

    private final String originalMediaType;

    DocumentFormat(String originalMediaType) {
        this.originalMediaType = originalMediaType;
    }

    String originalMediaType() { return originalMediaType; }
}
