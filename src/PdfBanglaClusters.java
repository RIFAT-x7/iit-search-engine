import java.io.IOException;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDVectorFont;
import org.apache.pdfbox.text.TextPosition;

/** Repairs only adjacent, already mapped glyphs before PDFBox sorts positions. */
final class PdfBanglaClusters {
    private static final int MAX_OUTLINE_CHECKS = 64;
    private final Map<PDFont, Map<Integer, Boolean>> inkByCode = new IdentityHashMap<>();
    private int outlineChecks;

    void repair(List<TextPosition> glyphs) throws IOException {
        int write = 0;
        for (int read = 0; read < glyphs.size();) {
            TextPosition left = glyphs.get(read++);
            rejectKnownLegacy(left);
            if (read < glyphs.size() && validLeft(left)) {
                TextPosition next = glyphs.get(read);
                if (" ".equals(next.getUnicode()) && read + 1 < glyphs.size()) {
                    TextPosition right = glyphs.get(read + 1);
                    if (adjacent(left, next) && adjacent(next, right) && dependentMarks(right.getUnicode())
                            && hasInk(next)) {
                        left = combined(left, right, next);
                        read += 2;
                    }
                } else if (adjacent(left, next) && (dependentMarks(next.getUnicode())
                        || (left.getUnicode().endsWith("\u09cd") && next.getUnicode().length() == 1
                                && consonant(next.getUnicode().charAt(0))))) {
                    left = combined(left, next, left);
                    read++;
                }
            }
            glyphs.set(write++, left);
        }
        glyphs.subList(write, glyphs.size()).clear();
    }

    private static boolean validLeft(TextPosition position) {
        String text = position.getUnicode();
        return !text.isEmpty() && banglaLetter(text.codePointAt(0)) && position.getRotation() == 0
                && position.getFont().getCOSObject().containsKey(COSName.TO_UNICODE);
    }

    private static boolean adjacent(TextPosition left, TextPosition right) {
        if (left.getFont() != right.getFont() || left.getDir() != 0 || right.getDir() != 0
                || left.getRotation() != right.getRotation() || left.getFontSizeInPt() != right.getFontSizeInPt()
                || Math.abs(left.getYDirAdj() - right.getYDirAdj()) > 0.5f) { return false; }
        float tolerance = Math.min(4f, left.getWidthOfSpace() * 0.5f);
        float gap = right.getXDirAdj() - left.getXDirAdj() - left.getWidthDirAdj();
        return tolerance > 0 && Math.abs(gap) <= tolerance && !right.getUnicode().isEmpty();
    }

    private boolean hasInk(TextPosition position) throws IOException {
        PDFont font = position.getFont();
        if (!(font instanceof PDVectorFont vector) || !font.isEmbedded() || font.isDamaged()
                || !font.getCOSObject().containsKey(COSName.TO_UNICODE)
                || position.getCharacterCodes().length != 1) { return false; }
        int code = position.getCharacterCodes()[0];
        Map<Integer, Boolean> codes = inkByCode.get(font);
        if (codes != null && codes.containsKey(code)) { return codes.get(code); }
        if (outlineChecks == MAX_OUTLINE_CHECKS) { return false; }
        outlineChecks++;
        boolean ink = " ".equals(font.toUnicode(code)) && vector.hasGlyph(code)
                && !vector.getPath(code).getBounds2D().isEmpty();
        inkByCode.computeIfAbsent(font, unused -> new HashMap<>()).put(code, ink);
        return ink;
    }

    private static TextPosition combined(TextPosition left, TextPosition right, TextPosition middle) {
        float end = Math.max(Math.max(left.getEndX(), right.getEndX()), middle.getEndX());
        return new TextPosition(left.getRotation(), left.getPageWidth(), left.getPageHeight(),
                left.getTextMatrix(), end, left.getEndY(),
                Math.max(left.getHeight(), right.getHeight()), end - left.getTextMatrix().getTranslateX(),
                left.getWidthOfSpace(), left.getUnicode() + right.getUnicode(), left.getCharacterCodes(),
                left.getFont(), left.getFontSize(), (int) left.getFontSizeInPt());
    }

    private static boolean banglaLetter(int point) {
        return point >= 0x0980 && point <= 0x09ff && Character.isLetter(point);
    }

    private static boolean consonant(int point) {
        return (point >= 0x0995 && point <= 0x09b9 || point >= 0x09dc && point <= 0x09df
                || point == 0x09ce) && banglaLetter(point);
    }

    private static boolean dependentMarks(String text) {
        if (text.isEmpty()) { return false; }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (!(c >= '\u0981' && c <= '\u0983' || c == '\u09bc' || c >= '\u09be' && c <= '\u09cd'
                    || c == '\u09d7') || !isMark(c)) { return false; }
        }
        return true;
    }

    private static boolean isMark(char c) {
        int type = Character.getType(c);
        return type == Character.NON_SPACING_MARK || type == Character.COMBINING_SPACING_MARK;
    }

    private static void rejectKnownLegacy(TextPosition position) throws DocumentExtractionException {
        String name = position.getFont().getName();
        if (name == null) { return; }
        int start = name.length() > 7 && name.charAt(6) == '+' ? 7 : 0;
        if (!name.regionMatches(true, start, "sutonnymj", 0, 9)) { return; }
        String family = name.substring(start).toLowerCase(Locale.ROOT);
        if (!(family.equals("sutonnymj") || family.equals("sutonnymj-regular")
                || family.equals("sutonnymj-bold") || family.equals("sutonnymj-italic")
                || family.equals("sutonnymj-bolditalic"))) { return; }
        if (position.getUnicode().codePoints().anyMatch(cp -> Character.isLetter(cp) && !banglaLetter(cp))) {
            throw new DocumentExtractionException(DocumentExtractionException.Reason.PDF_LEGACY_FONT);
        }
    }
}
