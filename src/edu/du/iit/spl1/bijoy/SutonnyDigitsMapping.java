package edu.du.iit.spl1.bijoy;

/** A deliberately limited Bijoy 2000 digit mapping, not a complete text converter. */
public final class SutonnyDigitsMapping implements VersionedLegacyMapping {
    @Override
    public String version() { return "sutonny-2000-digits-1"; }

    @Override
    public boolean supports(LegacyEncoding variant) { return variant == LegacyEncoding.BIJOY_2000; }

    @Override
    public Match match(String selectedText, int offset, LegacyEncoding variant) {
        if (!supports(variant)) { throw new IllegalArgumentException("Unsupported encoding variant"); }
        int codePoint = selectedText.codePointAt(offset);
        int length = Character.charCount(codePoint);
        if (codePoint >= '0' && codePoint <= '9') {
            return new Match(Kind.MAPPED, length, String.valueOf((char) ('\u09e6' + codePoint - '0')));
        }
        return new Match(Kind.UNSUPPORTED, length, null);
    }
}
