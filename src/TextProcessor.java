import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class TextProcessor {
    private static final String[] STOP_WORDS = {
        "a", "an", "the", "and", "or", "is", "are", "of", "to", "in", "for", "with"
    };

    public List<String> process(String text) {
        List<String> tokens = new ArrayList<>();
        for (String token : tokenize(text)) {
            if (!isStopWord(token)) {
                tokens.add(token);
            }
        }
        return tokens;
    }

    // Complete normalized sequence, including stop words, for positional indexing.
    public List<String> tokenize(String text) {
        List<String> tokens = new ArrayList<>();
        String normalized = Normalizer.normalize(
                Normalizer.normalize(text, Normalizer.Form.NFC).toLowerCase(Locale.ROOT),
                Normalizer.Form.NFC);
        StringBuilder word = new StringBuilder();

        for (int i = 0; i < normalized.length();) {
            int codePoint = normalized.codePointAt(i);
            int next = i + Character.charCount(codePoint);
            if (Character.isLetterOrDigit(codePoint)
                    || (!word.isEmpty() && (isMark(codePoint)
                    || isBanglaJoiner(normalized, i, next, codePoint)))) {
                word.appendCodePoint(codePoint);
            } else if (!word.isEmpty()) {
                tokens.add(word.toString());
                word.setLength(0);
            }
            i = next;
        }
        if (!word.isEmpty()) {
            tokens.add(word.toString());
        }
        return tokens;
    }

    private static boolean isMark(int codePoint) {
        return switch (Character.getType(codePoint)) {
            case Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK,
                    Character.ENCLOSING_MARK -> true;
            default -> false;
        };
    }

    // Keep a single joiner only between Bangla virama and a following consonant.
    // The preceding consonant may carry a nukta (including decomposed letters).
    private static boolean isBanglaJoiner(String text, int at, int next, int codePoint) {
        if ((codePoint != 0x200C && codePoint != 0x200D) || at < 2
                || text.charAt(at - 1) != '\u09CD' || next == text.length()) {
            return false;
        }
        int base = at - 2;
        if (text.charAt(base) == '\u09BC') {
            base--;
        }
        return base >= 0 && isBanglaConsonant(text.charAt(base))
                && isBanglaConsonant(text.codePointAt(next));
    }

    private static boolean isBanglaConsonant(int codePoint) {
        return (codePoint >= 0x0995 && codePoint <= 0x09B9 && Character.isLetter(codePoint))
                || codePoint == 0x09CE;
    }

    static boolean isStopWord(String token) {
        for (String stopWord : STOP_WORDS) {
            if (token.equals(stopWord)) {
                return true;
            }
        }
        return false;
    }
}
