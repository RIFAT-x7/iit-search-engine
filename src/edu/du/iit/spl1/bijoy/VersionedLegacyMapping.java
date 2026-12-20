package edu.du.iit.spl1.bijoy;

/** Caller-supplied rules. Offsets and lengths are measured in UTF-16 units. */
public interface VersionedLegacyMapping {
    String version();
    boolean supports(LegacyEncoding variant);

    /** Return a decision for the beginning of the supplied selected span. */
    Match match(String selectedText, int offset, LegacyEncoding variant);

    enum Kind { MAPPED, UNKNOWN, UNSUPPORTED }

    record Match(Kind kind, int length, String replacement) {
        public Match {
            if (kind == null || length <= 0 || (kind == Kind.MAPPED) != (replacement != null)) {
                throw new IllegalArgumentException("Invalid mapping decision");
            }
        }
    }
}
