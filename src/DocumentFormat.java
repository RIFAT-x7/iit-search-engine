enum DocumentFormat {
    TXT("text/plain; charset=utf-8"),
    PDF("application/pdf"),
    DOCX("application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
    DOC("application/msword"),
    PNG("image/png"),
    JPEG("image/jpeg");

    private final String originalMediaType;

    DocumentFormat(String originalMediaType) {
        this.originalMediaType = originalMediaType;
    }

    String originalMediaType() { return originalMediaType; }
    boolean image() { return this == PNG || this == JPEG; }
}
