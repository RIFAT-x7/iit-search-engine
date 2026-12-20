package edu.du.iit.spl1.bijoy;

/** Explicit conversion of one selected text span; no automatic detection is performed. */
public interface BijoyConverter {
    ConversionResult convert(String text, int start, int end, LegacyEncoding variant);
}
