package edu.du.iit.spl1.bijoy;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;

// SPDX-License-Identifier: MIT
// Ordering adapted from BanglaKit normalize.rs and transliterate.rs.
// Copyright (c) 2025 Aniruddha Adhikary
// Copyright (c) 2022-2025 Anindya Shiddhartha (avro.py upstream)
// Full notices: docs/BIJOY_DIGITS_ATTRIBUTION.md.

/** Explicit Bijoy 2000 conversion for text known to use the SutonnyMJ layout. */
public final class SutonnyMjConverter implements BijoyConverter {
    public static final String MAPPING_VERSION = "sutonny-2000-banglakit-3";
    private static final char VIRAMA = '\u09cd';
    private static final char REPH = '\ufdd0';
    private static final char SOFT_HYPHEN = '\u00ad';
    private static final String LITERAL_PUNCTUATION = ".,!?;:()[]{}\"'/-+%=";

    @Override
    public ConversionResult convert(String text, int start, int end, LegacyEncoding variant) {
        RuleBasedBijoyConverter.validateSelection(text, start, end);
        if (variant != LegacyEncoding.BIJOY_2000) {
            throw new IllegalArgumentException("Unsupported encoding variant");
        }
        var output = new StringBuilder(text.length()).append(text, 0, start);
        var issues = new ArrayList<ConversionResult.Issue>();
        for (int i = start; i < end;) {
            int cp = text.codePointAt(i);
            if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) {
                output.appendCodePoint(cp);
                i += Character.charCount(cp);
                continue;
            }
            int next = i + Character.charCount(cp);
            while (next < end && !Character.isWhitespace(text.codePointAt(next))
                    && !Character.isSpaceChar(text.codePointAt(next))) {
                next += Character.charCount(text.codePointAt(next));
            }
            output.append(convertToken(text.substring(i, next), i, issues));
            i = next;
        }
        output.append(text, end, text.length());
        return new ConversionResult(output.toString(), MAPPING_VERSION, issues);
    }

    private static String convertToken(String token, int offset, List<ConversionResult.Issue> issues) {
        if (token.codePoints().anyMatch(SutonnyMjConverter::bengali)) {
            if (token.codePoints().allMatch(cp -> bengali(cp) || literal(cp)
                    || cp == 0x200c || cp == 0x200d || cp == 0x0964 || cp == 0x0965)) {
                return token;
            }
            return unresolved(token, offset, issues);
        }
        // BanglaKit treats this glyph as ksha. An isolated pilcrow lacks the
        // word context that distinguishes that reading from literal punctuation.
        if (token.indexOf('\u00b6') >= 0 && token.codePoints().allMatch(cp -> cp == 0x00b6 || literal(cp))) {
            return unresolved(token, offset, issues);
        }
        String mapped = substitute(token);
        if (mapped == null) { return unresolved(token, offset, issues); }
        String ordered = softHyphenLa(mapped);
        ordered = moveOverSubjoined(ordered, true);
        ordered = movePreBaseVowels(ordered);
        ordered = moveOverSubjoined(ordered, false);
        ordered = moveMarks(ordered);
        ordered = resolveReph(ordered);
        if (ordered == null) { return unresolved(token, offset, issues); }
        // The legacy reph marker can sit between the visual halves of o-kar or au-kar.
        ordered = ordered.replace("\u09c7\u09be", "\u09cb").replace("\u09c7\u09d7", "\u09cc");
        if (!validMarks(ordered)) { return unresolved(token, offset, issues); }
        return Normalizer.normalize(ordered, Normalizer.Form.NFC);
    }

    private static String unresolved(String token, int offset, List<ConversionResult.Issue> issues) {
        issues.add(new ConversionResult.Issue(offset, offset + token.length(), VersionedLegacyMapping.Kind.UNSUPPORTED));
        return token;
    }

    private static String substitute(String source) {
        var replacements = new String[source.length()];
        var covered = new boolean[source.length()];
        // The reference does separate global passes by key length. Reserving
        // matched source positions avoids scanning replacement text again.
        for (int length = 3; length >= 1; length--) {
            for (int i = 0; i + length <= source.length(); i++) {
                boolean free = true;
                for (int j = i; j < i + length; j++) { free &= !covered[j]; }
                if (!free) { continue; }
                String mapped = SutonnyMjTable.GLYPHS.get(source.substring(i, i + length));
                if (mapped != null) {
                    replacements[i] = mapped;
                    java.util.Arrays.fill(covered, i, i + length, true);
                }
            }
        }
        var out = new StringBuilder();
        for (int i = 0; i < source.length(); i++) {
            if (replacements[i] != null) { out.append(replacements[i]); }
            else if (!covered[i]) {
                char c = source.charAt(i);
                if (!literal(c) && c != SOFT_HYPHEN) { return null; }
                out.append(c);
            }
        }
        return out.toString();
    }

    private static String softHyphenLa(String text) {
        var out = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == SOFT_HYPHEN && i > 0 && consonant(text.charAt(i - 1))) {
                out.append(VIRAMA).append('\u09b2');
            } else if (c == SOFT_HYPHEN && i > 1 && text.charAt(i - 1) == VIRAMA
                    && consonant(text.charAt(i - 2))) {
                out.append('\u09b2');
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static String moveOverSubjoined(String text, boolean rephPass) {
        var out = new StringBuilder();
        for (int i = 0; i < text.length();) {
            char c = text.charAt(i);
            int end = (rephPass ? c == REPH : vowelSign(c)) ? clusterTail(text, i + 1) : i + 1;
            out.append(text, i + 1, end).append(c);
            i = end;
        }
        return out.toString();
    }

    private static String movePreBaseVowels(String text) {
        var out = new StringBuilder();
        for (int i = 0; i < text.length();) {
            char c = text.charAt(i);
            if ((c == '\u09bf' || c == '\u09c7' || c == '\u09c8') && i + 1 < text.length()
                    && consonant(text.charAt(i + 1))) {
                int baseEnd = i + 2;
                if (baseEnd < text.length() && text.charAt(baseEnd) == '\u200d') { baseEnd++; }
                int end = clusterTail(text, baseEnd);
                out.append(text, i + 1, end).append(c);
                i = end;
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private static int clusterTail(String text, int position) {
        while (position + 1 < text.length() && text.charAt(position) == VIRAMA
                && consonant(text.charAt(position + 1))) {
            position += 2;
        }
        return position;
    }

    private static String moveMarks(String text) {
        var out = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (nasalOrVisarga(c) && i + 1 < text.length() && vowelSign(text.charAt(i + 1))) {
                out.append(text.charAt(++i));
            }
            out.append(c);
        }
        return out.toString();
    }

    private static String resolveReph(String text) {
        var out = new StringBuilder();
        int clusterStart = -1;
        boolean hasReph = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == REPH) {
                if (clusterStart >= 0) {
                    if (hasReph) { return null; }
                    out.insert(clusterStart, "\u09b0\u09cd");
                    hasReph = true;
                } else if (i + 1 < text.length() && consonant(text.charAt(i + 1))) {
                    clusterStart = out.length();
                    out.append("\u09b0\u09cd");
                    hasReph = true;
                } else { return null; }
                continue;
            }
            char previous = out.isEmpty() ? 0 : out.charAt(out.length() - 1);
            if (consonant(c) && !(previous == VIRAMA && clusterStart >= 0)) {
                clusterStart = out.length();
                hasReph = false;
            } else if (!consonant(c) && !vowelSign(c) && c != VIRAMA && c != '\u200d'
                    && !nasalOrVisarga(c)) {
                clusterStart = -1;
                hasReph = false;
            }
            out.append(c);
        }
        return out.toString();
    }

    private static boolean validMarks(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            char previous = i == 0 ? 0 : text.charAt(i - 1);
            // Unicode permits initial অ/এ followed by ya-phalaa and aa.
            boolean initialYaPhalaa = c == VIRAMA && (previous == '\u0985' || previous == '\u098f')
                    && i + 2 < text.length() && text.charAt(i + 1) == '\u09af'
                    && text.charAt(i + 2) == '\u09be';
            if ((vowelSign(c) || c == VIRAMA) && !consonant(previous) && !initialYaPhalaa
                    && !(c == VIRAMA && previous == '\u200d')) { return false; }
            if (nasalOrVisarga(c) && !(consonant(previous) || vowelSign(previous)
                    || previous >= '\u0985' && previous <= '\u0994')) { return false; }
            if (c == '\u09d7') { return false; } // AU tail must have paired with e-kar.
        }
        return true;
    }

    private static boolean literal(int cp) { return LITERAL_PUNCTUATION.indexOf(cp) >= 0; }
    private static boolean bengali(int cp) { return cp >= 0x0980 && cp <= 0x09ff; }
    private static boolean consonant(char c) {
        return c >= '\u0995' && c <= '\u09b9' || c == '\u09dc' || c == '\u09dd' || c == '\u09df' || c == '\u09ce';
    }
    private static boolean vowelSign(char c) {
        return "\u09be\u09bf\u09c0\u09c1\u09c2\u09c3\u09c7\u09c8\u09cb\u09cc\u09d7".indexOf(c) >= 0;
    }
    private static boolean nasalOrVisarga(char c) { return c >= '\u0981' && c <= '\u0983'; }
}
