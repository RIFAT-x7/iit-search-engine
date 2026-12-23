import java.io.IOException;
import java.io.Writer;
import java.util.List;
import java.util.ArrayList;
import java.util.Objects;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.apache.pdfbox.pdfparser.PDFParser;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.text.PDFTextStripper;

final class PdfTextExtractor {
    // Initial adapter limits for local academic PDFs.
    static final int MAX_INPUT_BYTES = 1_048_576;
    static final int MAX_PAGES = 50;
    static final int MAX_TEXT_UNITS = 200_000;
    static final int MAX_TOKEN_POSITIONS = 50_000;

    private PdfTextExtractor() { }

    static String extract(byte[] originalBytes) throws DocumentExtractionException {
        return extract(originalBytes, null, false).text();
    }

    static ExtractedDocument extractManaged(byte[] originalBytes, PdfOcr ocr) throws DocumentExtractionException {
        return extract(originalBytes, ocr, true);
    }

    private static ExtractedDocument extract(byte[] originalBytes, PdfOcr ocr, boolean classify) throws DocumentExtractionException {
        if (originalBytes == null) { throw failure(DocumentExtractionException.Reason.INVALID_PDF); }
        if (originalBytes.length > MAX_INPUT_BYTES) { throw failure(DocumentExtractionException.Reason.INPUT_LIMIT); }
        byte[] bytes = originalBytes.clone();
        validateHeader(bytes);

        // A returned PDDocument closes its source. The outer resource covers parser setup and failure as well.
        try (RandomAccessReadBuffer source = new RandomAccessReadBuffer(bytes);
             PDDocument document = parse(source);
             CanonicalWriter writer = new CanonicalWriter()) {
            if (document.isEncrypted() || !document.getCurrentAccessPermission().canExtractContent()) {
                throw failure(DocumentExtractionException.Reason.ENCRYPTED_OR_RESTRICTED);
            }
            int pageCount = countPages(document);
            var stripper = new PhysicalPageStripper(pageCount, writer, classify);
            stripper.writeText(document, writer);
            String text = writer.finish();
            if (classify) {
                ExtractedDocument result = stripper.complete(document, text, ocr);
                text = result.text();
                if (result.source() != ExtractedDocument.Source.NATIVE) { return result; }
            }
            if (text.codePoints().noneMatch(PdfTextExtractor::isMeaningful)) {
                throw failure(DocumentExtractionException.Reason.NO_MEANINGFUL_TEXT);
            }
            if (new TextProcessor().tokenize(text).size() > MAX_TOKEN_POSITIONS) {
                throw failure(DocumentExtractionException.Reason.TOKEN_LIMIT);
            }
            return ExtractedDocument.nativeText(text);
        } catch (DocumentExtractionException error) {
            // A close failure can attach a library exception with an unsanitized message.
            throw failure(error.reason());
        } catch (IOException | RuntimeException error) {
            throw failure(DocumentExtractionException.Reason.PARSER_FAILURE);
        }
    }

    private static void validateHeader(byte[] bytes) throws DocumentExtractionException {
        if (bytes.length < 9 || bytes[0] != '%' || bytes[1] != 'P' || bytes[2] != 'D'
                || bytes[3] != 'F' || bytes[4] != '-' || bytes[6] != '.'
                || (bytes[8] != '\r' && bytes[8] != '\n')) {
            throw failure(DocumentExtractionException.Reason.INVALID_PDF);
        }
        boolean version1 = bytes[5] == '1' && bytes[7] >= '0' && bytes[7] <= '7';
        boolean version2 = bytes[5] == '2' && bytes[7] == '0';
        if (!version1 && !version2) { throw failure(DocumentExtractionException.Reason.INVALID_PDF); }
    }

    private static PDDocument parse(RandomAccessReadBuffer source) throws DocumentExtractionException {
        try {
            return new UnencryptedParser(source).parse(false);
        } catch (DocumentExtractionException error) {
            throw error;
        } catch (IOException | RuntimeException error) {
            throw failure(DocumentExtractionException.Reason.INVALID_PDF);
        }
    }

    private static int countPages(PDDocument document) throws DocumentExtractionException {
        int declared = document.getNumberOfPages();
        if (declared > MAX_PAGES) { throw failure(DocumentExtractionException.Reason.PAGE_LIMIT); }
        int actual = 0;
        for (PDPage page : document.getPages()) {
            if (++actual > MAX_PAGES) { throw failure(DocumentExtractionException.Reason.PAGE_LIMIT); }
            validatePageContents(page.getCOSObject().getDictionaryObject(COSName.CONTENTS));
        }
        if (actual != declared) { throw failure(DocumentExtractionException.Reason.INVALID_PDF); }
        return actual;
    }

    private static void validatePageContents(COSBase contents) throws DocumentExtractionException {
        if (contents == null) { return; }
        if (contents instanceof COSArray streams) {
            for (int i = 0; i < streams.size(); i++) { requireLocalStream(streams.getObject(i)); }
        } else {
            requireLocalStream(contents);
        }
    }

    private static void requireLocalStream(COSBase contents) throws DocumentExtractionException {
        if (!(contents instanceof COSStream stream) || stream.containsKey(COSName.F)) {
            throw failure(DocumentExtractionException.Reason.INVALID_PDF);
        }
    }

    private static boolean isMeaningful(int codePoint) {
        if (codePoint == 0xfffd) { return false; }
        if (Character.isLetterOrDigit(codePoint)) { return true; }
        return switch (Character.getType(codePoint)) {
            case Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION,
                 Character.END_PUNCTUATION, Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION,
                 Character.OTHER_PUNCTUATION, Character.MATH_SYMBOL, Character.CURRENCY_SYMBOL,
                 Character.MODIFIER_SYMBOL, Character.OTHER_SYMBOL -> true;
            default -> false;
        };
    }

    private static DocumentExtractionException failure(DocumentExtractionException.Reason reason) {
        return new DocumentExtractionException(reason);
    }

    private static final class UnencryptedParser extends PDFParser {
        UnencryptedParser(RandomAccessReadBuffer source) throws IOException { super(source); }

        @Override
        protected void prepareDecryption() throws IOException {
            // The effective trailer is installed before PDFBox selects any security handler.
            if (document.getTrailer().containsKey(COSName.ENCRYPT)) {
                throw failure(DocumentExtractionException.Reason.ENCRYPTED_OR_RESTRICTED);
            }
        }
    }

    private static final class PhysicalPageStripper extends PDFTextStripper {
        private final int pageCount;
        private final CanonicalWriter writer;
        private final PdfBanglaClusters bangla = new PdfBanglaClusters();
        private final int[] ends;
        private final boolean[] images;
        private int physicalPage = 1;

        PhysicalPageStripper(int pageCount, CanonicalWriter writer, boolean classify) {
            this.pageCount = pageCount;
            this.writer = writer;
            ends = classify ? new int[pageCount] : null;
            images = classify ? new boolean[pageCount] : null;
            setSortByPosition(true);
            setShouldSeparateByBeads(false);
            setSuppressDuplicateOverlappingText(true);
            setIgnoreContentStreamSpaceGlyphs(false);
            setAddMoreFormatting(false);
            setWordSeparator(" ");
            setLineSeparator("\n");
            setPageStart("");
            setPageEnd("");
        }

        @Override
        protected void startPage(PDPage page) throws IOException {
            advanceTo(getCurrentPageNo());
        }

        @Override
        protected void writePage() throws IOException {
            // PDFBox has decoded glyphs in stream order and has yet to sort them by position.
            for (var article : getCharactersByArticle()) { bangla.repair(article); }
            super.writePage();
        }

        @Override
        protected void endPage(PDPage page) throws IOException {
            writer.endPage();
            if (ends != null) { ends[physicalPage - 1] = writer.text.length(); }
        }

        @Override
        protected void endDocument(PDDocument document) throws IOException {
            advanceTo(pageCount);
        }

        private void advanceTo(int page) throws IOException {
            // PDFBox skips contentless pages but still increments the physical page number.
            while (physicalPage < page) {
                if (ends != null) { ends[physicalPage - 1] = writer.text.length(); }
                writer.write("\n\n");
                physicalPage++;
            }
        }

        @Override
        protected void processOperator(Operator operator, List<COSBase> operands) throws IOException {
            if (images != null && !images[physicalPage - 1]) {
                if ("BI".equals(operator.getName())) {
                    images[physicalPage - 1] = true;
                } else if ("Do".equals(operator.getName()) && !operands.isEmpty()
                        && operands.getFirst() instanceof COSName id && getResources() != null) {
                    images[physicalPage - 1] = getResources().isImageXObject(id);
                }
            }
            super.processOperator(operator, operands);
        }

        ExtractedDocument complete(PDDocument document, String text, PdfOcr ocr) throws IOException {
            var pages = new ArrayList<String>(pageCount);
            var scans = new ArrayList<Integer>();
            boolean nativeText = false;
            int start = 0;
            for (int i = 0; i < pageCount; i++) {
                int end = i == pageCount - 1 ? text.length() : ends[i];
                String page = text.substring(start, end);
                pages.add(page);
                // Digits and a lone letter do not prevent OCR on an image page.
                boolean nativeWords = page.codePoints().filter(Character::isLetter).limit(2).count() == 2;
                if (!nativeWords && images[i]) { scans.add(i); }
                else if (page.codePoints().anyMatch(PdfTextExtractor::isMeaningful)) { nativeText = true; }
                start = end + 2;
            }
            if (scans.isEmpty()) { return ExtractedDocument.nativeText(text); }
            if (ocr == null) {
                throw failure(DocumentExtractionException.Reason.OCR_UNAVAILABLE);
            }
            ocr.recognize(document, pages, scans);
            // Form feed separates pages in text containing OCR. The index and
            // browser both treat it as a hard phrase boundary.
            String result = String.join("\n\f\n", pages);
            return OcrWorker.checked(result, nativeText ? ExtractedDocument.Source.MIXED : ExtractedDocument.Source.OCR);
        }

        @Override
        protected void operatorException(Operator operator, List<COSBase> operands, IOException error) throws IOException {
            throw error;
        }
    }

    static final class CanonicalWriter extends Writer {
        private final StringBuilder text = new StringBuilder();
        private boolean afterCr;
        private char highSurrogate;

        @Override
        public void write(char[] chars, int offset, int length) throws IOException {
            Objects.checkFromIndexSize(offset, length, chars.length);
            for (int i = offset; i < offset + length; i++) { write(chars[i]); }
        }

        @Override
        public void write(String string, int offset, int length) throws IOException {
            Objects.checkFromIndexSize(offset, length, string.length());
            for (int i = offset; i < offset + length; i++) { write(string.charAt(i)); }
        }

        @Override
        public void write(int value) throws IOException {
            char c = (char) value;
            if (afterCr) {
                afterCr = false;
                if (c == '\n') { return; }
            }
            if (highSurrogate != 0) {
                if (!Character.isLowSurrogate(c)) { throw failure(DocumentExtractionException.Reason.INVALID_PDF); }
                reserve(2);
                text.append(highSurrogate).append(c);
                highSurrogate = 0;
                return;
            }
            if (Character.isLowSurrogate(c) || c == 0) { throw failure(DocumentExtractionException.Reason.INVALID_PDF); }
            if (Character.isHighSurrogate(c)) {
                highSurrogate = c;
                return;
            }
            if (c == '\ufeff' && text.isEmpty()) { return; }
            afterCr = c == '\r';
            reserve(1);
            if (afterCr || c == '\n' || c == '\u0085' || c == '\u2028' || c == '\u2029') { text.append('\n'); }
            else { text.append(Character.isISOControl(c) ? ' ' : c); }
        }

        private void reserve(int units) throws DocumentExtractionException {
            if (units > MAX_TEXT_UNITS - text.length()) { throw failure(DocumentExtractionException.Reason.TEXT_LIMIT); }
        }

        void endPage() throws DocumentExtractionException {
            if (highSurrogate != 0) { throw failure(DocumentExtractionException.Reason.INVALID_PDF); }
            afterCr = false;
        }

        String finish() throws DocumentExtractionException {
            endPage();
            return text.toString();
        }

        @Override
        public void flush() { }

        @Override
        public void close() { }
    }
}
