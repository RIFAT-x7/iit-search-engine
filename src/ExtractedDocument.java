record ExtractedDocument(String text, Source source) {
    enum Source {
        NATIVE, OCR, MIXED;

        String wireName() { return name().toLowerCase(java.util.Locale.ROOT); }
    }

    static ExtractedDocument nativeText(String text) { return new ExtractedDocument(text, Source.NATIVE); }
}
