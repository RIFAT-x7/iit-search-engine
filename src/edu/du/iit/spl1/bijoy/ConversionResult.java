package edu.du.iit.spl1.bijoy;

import java.util.List;
import java.util.Objects;

/** Converted text and diagnostics; offsets refer to UTF-16 units in the input. */
public record ConversionResult(String text, String mappingVersion, List<Issue> issues) {
    public ConversionResult {
        Objects.requireNonNull(text);
        Objects.requireNonNull(mappingVersion);
        issues = List.copyOf(issues);
    }

    public record Issue(int start, int end, VersionedLegacyMapping.Kind kind) {
        public Issue {
            if (start < 0 || end <= start || kind == null || kind == VersionedLegacyMapping.Kind.MAPPED) {
                throw new IllegalArgumentException("Invalid issue");
            }
        }
    }
}
