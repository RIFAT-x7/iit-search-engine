package edu.du.iit.spl1.bijoy;

import java.util.ArrayList;
import java.util.Objects;

/** Infrastructure only: no Bijoy mapping or automatic selection is supplied. */
public final class RuleBasedBijoyConverter implements BijoyConverter {
    private final VersionedLegacyMapping mapping;
    private final String version;

    public RuleBasedBijoyConverter(VersionedLegacyMapping mapping) {
        this.mapping = Objects.requireNonNull(mapping);
        version = Objects.requireNonNull(mapping.version());
        if (version.isBlank()) { throw new IllegalArgumentException("Mapping version is required"); }
    }

    @Override
    public ConversionResult convert(String text, int start, int end, LegacyEncoding variant) {
        Objects.requireNonNull(variant);
        validateSelection(text, start, end);
        if (!mapping.supports(variant)) { throw new IllegalArgumentException("Unsupported encoding variant"); }
        String selected = text.substring(start, end);
        var result = new StringBuilder(text.length()).append(text, 0, start);
        var issues = new ArrayList<ConversionResult.Issue>();
        for (int offset = 0; offset < selected.length();) {
            var match = Objects.requireNonNull(mapping.match(selected, offset, variant), "mapping decision");
            int next = offset + match.length();
            if (next < offset || next > selected.length() || splitsPair(selected, next)) {
                throw new IllegalArgumentException("Mapping decision crosses selection or character boundary");
            }
            if (match.kind() == VersionedLegacyMapping.Kind.MAPPED) {
                requireWellFormed(match.replacement());
                result.append(match.replacement());
            } else {
                result.append(selected, offset, next);
                issues.add(new ConversionResult.Issue(start + offset, start + next, match.kind()));
            }
            offset = next;
        }
        result.append(text, end, text.length());
        return new ConversionResult(result.toString(), version, issues);
    }

    static void validateSelection(String text, int start, int end) {
        Objects.requireNonNull(text);
        if (start < 0 || end < start || end > text.length() || splitsPair(text, start) || splitsPair(text, end)) {
            throw new IllegalArgumentException("Invalid selection");
        }
        requireWellFormed(text);
    }

    private static boolean splitsPair(String value, int index) {
        return index > 0 && index < value.length() && Character.isHighSurrogate(value.charAt(index - 1))
                && Character.isLowSurrogate(value.charAt(index));
    }

    private static void requireWellFormed(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (++i == value.length() || !Character.isLowSurrogate(value.charAt(i))) {
                    throw new IllegalArgumentException("Malformed UTF-16");
                }
            } else if (Character.isLowSurrogate(c)) {
                throw new IllegalArgumentException("Malformed UTF-16");
            }
        }
    }
}
