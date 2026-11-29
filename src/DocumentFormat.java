enum DocumentFormat {
    TXT("text/plain; charset=utf-8");

    private final String originalMediaType;

    DocumentFormat(String originalMediaType) {
        this.originalMediaType = originalMediaType;
    }

    String originalMediaType() { return originalMediaType; }
}
