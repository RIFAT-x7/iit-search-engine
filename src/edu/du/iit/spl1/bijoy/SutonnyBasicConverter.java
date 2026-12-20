package edu.du.iit.spl1.bijoy;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Objects;

/** Limited, explicit Bijoy 2000 conversion. Unsupported sequences are reported. */
public final class SutonnyBasicConverter implements BijoyConverter {
    private static final String LEGACY = "ABCDEFGHIJK L M N O P Q R S T U V W X Y Z_`abcdefghijklmnopqrstuvwxyz".replace(" ", "");
    private static final String UNICODE = "\u0985\u0987\u0988\u0989\u098a\u098b\u098f\u0990\u0993\u0994"
            + "\u0995\u0996\u0997\u0998\u0999\u099a\u099b\u099c\u099d\u099e"
            + "\u099f\u09a0\u09a1\u09a2\u09a3\u09a4\u09a5\u09a6\u09a7\u09a8"
            + "\u09aa\u09ab\u09ac\u09ad\u09ae\u09af\u09b0\u09b2\u09b6\u09b7"
            + "\u09b8\u09b9\u09dc\u09dd\u09df\u09ce\u0982\u0983\u0981\u09be"
            + "\u09bf\u09c0\u09c1\u09c1";

    @Override
    public ConversionResult convert(String text, int start, int end, LegacyEncoding variant) {
        Objects.requireNonNull(text);
        Objects.requireNonNull(variant);
        if (variant != LegacyEncoding.BIJOY_2000 || start < 0 || end < start || end > text.length()) {
            throw new IllegalArgumentException("Unsupported variant or selection");
        }
        RuleBasedBijoyConverter.validateSelection(text, start, end);
        var output = new StringBuilder();
        var issues = new ArrayList<ConversionResult.Issue>();
        for (int i = start; i < end;) {
            int cp = text.codePointAt(i);
            int width = Character.charCount(cp);
            if (cp == 'A' && i + 1 < end && text.charAt(i + 1) == 'v') {
                output.append('\u0986'); i += 2; continue;
            }
            if (cp == 'w') {
                if (i + 1 < end && isConsonant(text.charAt(i + 1))) {
                    output.append(map(text.charAt(i + 1))).append('\u09bf'); i += 2; continue;
                }
                issues.add(new ConversionResult.Issue(i, i + width, VersionedLegacyMapping.Kind.UNSUPPORTED));
                output.appendCodePoint(cp); i += width; continue;
            }
            if ((cp == 'v' || cp == 'x' || cp == 'y' || cp == 'z')
                    && (output.isEmpty() || !isUnicodeConsonant(output.charAt(output.length() - 1)))) {
                issues.add(new ConversionResult.Issue(i, i + width, VersionedLegacyMapping.Kind.UNSUPPORTED));
                output.appendCodePoint(cp); i += width; continue;
            }
            if (cp >= '0' && cp <= '9') { output.append((char) ('\u09e6' + cp - '0')); }
            else if (cp == '|') { output.append('\u0964'); }
            else if (cp == ' ') { output.append(' '); }
            else if (cp <= 127 && LEGACY.indexOf((char) cp) >= 0) { output.append(map((char) cp)); }
            else {
                issues.add(new ConversionResult.Issue(i, i + width, VersionedLegacyMapping.Kind.UNSUPPORTED));
                output.appendCodePoint(cp);
            }
            i += width;
        }
        String converted = Normalizer.normalize(output, Normalizer.Form.NFC);
        return new ConversionResult(text.substring(0, start) + converted + text.substring(end),
                "sutonny-2000-basic-1", issues);
    }

    private static boolean isConsonant(char c) {
        return isUnicodeConsonant(map(c));
    }

    private static boolean isUnicodeConsonant(char c) { return c >= '\u0995' && c <= '\u09b9'; }

    private static char map(char c) {
        int index = LEGACY.indexOf(c);
        return index < 0 ? 0 : UNICODE.charAt(index);
    }
}
