package edu.du.iit.spl1.docworker;

import edu.du.iit.spl1.bijoy.BijoyConverter;
import edu.du.iit.spl1.bijoy.LegacyEncoding;
import edu.du.iit.spl1.bijoy.SutonnyMjConverter;
import edu.du.iit.spl1.docworker.protocol.BijoyRequest;
import edu.du.iit.spl1.docworker.protocol.BijoyRequest.Group;
import edu.du.iit.spl1.docworker.protocol.Frame;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

final class LogicalDoc {
    static final int HIDDEN = 1, INSERTED = 2, DELETED = 4, SPECIAL = 8;
    static final int REVISED = INSERTED | DELETED;
    static final int EXCLUDED = HIDDEN | REVISED;
    static final char BEGIN = 0x13, SEPARATOR = 0x14, END = 0x15, CELL = 0x07;
    static final int FIELD_DEPTH = 32;
    record Run(int start, int end, int flags, RunFont font) {
        Run(int start, int end, int flags) { this(start, end, flags, null); }
    }
    record RunFont(String ascii, String other) {
        boolean eligible(char ch) {
            var script = Character.UnicodeScript.of(ch);
            return !Character.isSurrogate(ch) && !Character.isISOControl(ch)
                    && ch != '\u2028' && ch != '\u2029'
                    && (script == Character.UnicodeScript.LATIN || script == Character.UnicodeScript.COMMON)
                    && "sutonnymj".equals(ch < 128 ? ascii : other);
        }
    }
    record LegacyConversion(LegacyEncoding variant, BijoyConverter converter, Predicate<String> select) {
        LegacyConversion {
            Objects.requireNonNull(variant);
            Objects.requireNonNull(converter);
            Objects.requireNonNull(select);
        }
    }
    record Marker(int cp, int control, int data) {}
    record FieldSpan(int separator, int end, int type, Boolean nested) {
        // Historical logical fixtures supply just the interpreted positions and type.
        FieldSpan(int separator, int end, int type) {
            this(separator, end, type, null);
        }
    }

    private final String raw;
    private final List<Run> runs;
    private final byte[] flags;
    private final boolean[] suppressed;

    LogicalDoc(String raw, List<Run> runs, List<Marker> markers, Map<Integer, FieldSpan> metadata,
               Set<Integer> footnotes) throws DocAdmission.Rejected {
        this.raw = raw;
        this.runs = List.copyOf(runs);
        flags = runCoverage(raw.length(), this.runs);
        suppressed = new boolean[raw.length()];
        scan(markers, metadata, footnotes);
    }

    static byte[] runCoverage(int length, List<Run> runs) throws DocAdmission.Rejected {
        byte[] flags = new byte[length];
        int cursor = 0;
        for (Run run : runs) {
            DocAdmission.require(run.start() == cursor && run.end() > cursor && run.end() <= length,
                    "run-coverage");
            DocAdmission.require((run.flags() & REVISED) != REVISED, "contradictory-revision-flags");
            Arrays.fill(flags, cursor, run.end(), (byte) run.flags());
            cursor = run.end();
        }
        DocAdmission.require(cursor == length, "incomplete-run-coverage");
        return flags;
    }

    private void scan(List<Marker> markers, Map<Integer, FieldSpan> metadata, Set<Integer> footnotes)
            throws DocAdmission.Rejected {
        var fields = new RawFieldModel(markers);
        int matchedNotes = 0;
        for (int cp = 0; cp < raw.length(); cp++) {
            char ch = raw.charAt(cp);
            boolean special = (flags[cp] & SPECIAL) != 0;
            if (ch >= BEGIN && ch <= END) {
                fields.accept(cp, ch, special);
                suppressed[cp] = true;
                continue;
            }
            if (ch == 2 && special && footnotes.contains(cp)) {
                DocAdmission.require(!fields.active(), "note-reference-inside-field");
                suppressed[cp] = true;
                matchedNotes++;
                continue;
            }
            DocAdmission.require(!special, "unsupported-special-character");
            if (ch == '\r' || ch == CELL) {
                DocAdmission.require(!fields.active(), "field-crosses-structural-boundary");
            } else {
                validateCharacter(cp, ch);
            }
            suppressed[cp] = fields.active() || (flags[cp] & EXCLUDED) != 0;
        }
        fields.finish(metadata);
        DocAdmission.require(matchedNotes == footnotes.size(), "missing-note-reference");
    }

    private void validateCharacter(int cp, char ch) throws DocAdmission.Rejected {
        DocAdmission.require(!Character.isISOControl(ch) || ch == '\t' || ch == 0x0B || ch == 0x85,
                "unsupported-text-control");
        if (Character.isHighSurrogate(ch)) {
            DocAdmission.require(cp + 1 < raw.length() && Character.isLowSurrogate(raw.charAt(cp + 1))
                    && flags[cp] == flags[cp + 1], "invalid-or-split-surrogate");
        } else if (Character.isLowSurrogate(ch)) {
            DocAdmission.require(cp > 0 && Character.isHighSurrogate(raw.charAt(cp - 1)),
                    "unpaired-low-surrogate");
        }
    }

    Renderer renderer() {
        return renderer(null);
    }

    Renderer renderer(LegacyConversion conversion) {
        return new Renderer(conversion, conversion != null);
    }

    Renderer protocolRenderer() { return new Renderer(null, true); }

    static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    final class Renderer {
        private final Sink sink = new Sink();
        private final LegacyConversion conversion;
        private final List<Group> candidates;
        private int cursor;
        private int runIndex;
        private int groupStart;
        private RunFont groupFont;
        private boolean anyBlock;
        private boolean bodyOpen;

        Renderer(LegacyConversion conversion, boolean collectGroups) {
            this.conversion = conversion;
            candidates = collectGroups ? new ArrayList<>() : null;
        }

        private void endGroup() {
            if (groupFont != null && groupStart < sink.value.length()) {
                candidates.add(new Group(groupStart, sink.value.length()));
            }
            groupFont = null;
        }

        private void accepted(char ch) throws DocAdmission.Rejected {
            if (candidates != null) {
                while (cursor >= runs.get(runIndex).end()) { runIndex++; }
                RunFont font = runs.get(runIndex).font();
                if (font == null || !font.eligible(ch)) {
                    endGroup();
                } else if (!font.equals(groupFont)) {
                    endGroup();
                    groupStart = sink.value.length();
                    groupFont = font;
                }
            }
            sink.write(ch == 0x0B || ch == 0x85 || ch == 0x2028 || ch == 0x2029 ? '\n' : ch);
        }

        private void block() throws DocAdmission.Rejected {
            if (anyBlock) { sink.write('\n'); }
            anyBlock = true;
        }

        void body(int end) throws DocAdmission.Rejected {
            if (!bodyOpen) { block(); }
            paragraph(end, '\r');
            bodyOpen = (flags[end - 1] & REVISED) != 0;
        }

        void startRow() throws DocAdmission.Rejected {
            DocAdmission.require(!bodyOpen, "revised-paragraph-joins-table");
            block();
        }

        void startCell(boolean first) throws DocAdmission.Rejected {
            if (!first) { sink.write('\t'); }
        }

        void cell(int end, boolean last) throws DocAdmission.Rejected {
            paragraph(end, last ? CELL : '\r');
            DocAdmission.require((flags[end - 1] & REVISED) == 0, "revised-table-boundary");
            if (!last) { sink.write('\n'); }
        }

        void rowEnd(int end) throws DocAdmission.Rejected {
            DocAdmission.require(end == cursor + 1, "row-terminator-must-own-one-position");
            cell(end, true);
        }

        private void paragraph(int end, char terminal) throws DocAdmission.Rejected {
            DocAdmission.require(end > cursor && end <= raw.length() && raw.charAt(end - 1) == terminal,
                    "paragraph-terminator-or-coverage");
            for (; cursor < end - 1; cursor++) {
                char ch = raw.charAt(cursor);
                DocAdmission.require(ch != '\r' && ch != CELL, "unowned-structural-control");
                if (!suppressed[cursor]) {
                    accepted(ch);
                } else {
                    endGroup();
                }
            }
            endGroup();
            cursor = end;
        }

        String finish() throws DocAdmission.Rejected, IOException {
            String original = original();
            if (conversion == null || candidates.isEmpty()) { return original; }
            return replace(original, group -> conversion.select().test(original.substring(group.start(), group.end())),
                    conversion.converter(), conversion.variant(), Frame.Status.PARSER_FAILURE);
        }

        Frame.Result finish(BijoyRequest request, byte[] documentDigest) throws DocAdmission.Rejected, IOException {
            String original = original();
            DocAdmission.require(candidates.size() <= BijoyRequest.MAX_GROUPS, Frame.Status.CANDIDATE_LIMIT,
                    "too-many-conversion-groups");
            var digest = sha256();
            digest.update(Frame.encode("DOCW-bijoy-2000-groups-" + BijoyRequest.CONVERTER_VERSION + "\n"));
            digest.update(documentDigest);
            digest.update(Frame.encode(new BijoyRequest.Selection("0".repeat(64), candidates).discoveryPayload()));
            digest.update((byte) 0);
            String binding = HexFormat.of().formatHex(digest.digest(Frame.encode(original)));
            if (request.mode() == BijoyRequest.Mode.DISCOVER) {
                return new Frame.Result(Frame.Status.DISCOVERED,
                        new BijoyRequest.Selection(binding, candidates).discoveryPayload());
            }
            var selected = new HashSet<>(request.selection().groups());
            DocAdmission.require(binding.equals(request.selection().binding())
                            && new HashSet<>(candidates).containsAll(selected),
                    Frame.Status.INVALID_SELECTION, "stale-or-ineligible-conversion-selection");
            return new Frame.Result(Frame.Status.OK, replace(original, selected::contains,
                    new SutonnyMjConverter(), LegacyEncoding.BIJOY_2000, Frame.Status.CONVERSION_FAILURE));
        }

        private String original() throws DocAdmission.Rejected, IOException {
            DocAdmission.require(cursor == raw.length() && !bodyOpen, "unclosed-paragraph-or-incomplete-ownership");
            return sink.finish();
        }

        private String replace(String original, Predicate<Group> select, BijoyConverter converter,
                               LegacyEncoding variant, Frame.Status failureStatus)
                throws DocAdmission.Rejected, IOException {
            var converted = new Sink();
            int offset = 0;
            for (Group span : candidates) {
                if (!select.test(span)) { continue; }
                converted.append(original, offset, span.start());
                String selected = original.substring(span.start(), span.end());
                String replacement = convertSelected(selected, converter, variant, failureStatus);
                converted.append(replacement, 0, replacement.length());
                offset = span.end();
            }
            converted.append(original, offset, original.length());
            return converted.finish();
        }

        private String convertSelected(String selected, BijoyConverter converter, LegacyEncoding variant,
                                       Frame.Status failureStatus) throws DocAdmission.Rejected {
            try {
                var result = converter.convert(selected, 0, selected.length(), variant);
                DocAdmission.require(result != null && result.issues().isEmpty() && !result.mappingVersion().isBlank(),
                        failureStatus, "unresolved-legacy-conversion");
                DocAdmission.require(result.text().codePoints().noneMatch(cp -> Character.isISOControl(cp)
                                || cp >= 0xd800 && cp <= 0xdfff || cp == 0x2028 || cp == 0x2029),
                        failureStatus, "invalid-legacy-conversion-text");
                return result.text();
            } catch (RuntimeException failure) {
                DocAdmission.log("rejected stage=legacy-conversion-failed");
                throw new DocAdmission.Rejected(failureStatus);
            }
        }
    }

    static final class Sink {
        private final StringBuilder value = new StringBuilder();

        void append(String text, int start, int end) throws DocAdmission.Rejected {
            DocAdmission.require(end - start <= Frame.MAX_UNITS - value.length(),
                    Frame.Status.OUTPUT_LIMIT, "utf16-output-limit");
            value.append(text, start, end);
        }

        void write(char ch) throws DocAdmission.Rejected {
            if (ch == '\ufeff' && value.isEmpty()) { return; }
            DocAdmission.require(value.length() < Frame.MAX_UNITS, Frame.Status.OUTPUT_LIMIT, "utf16-output-limit");
            value.append(ch);
        }

        String finish() throws DocAdmission.Rejected, IOException {
            String text = value.toString();
            DocAdmission.require(text.codePoints().anyMatch(LogicalDoc::meaningful), "no-meaningful-text");
            DocAdmission.require(Frame.encode(text).length <= Frame.MAX_PAYLOAD, Frame.Status.OUTPUT_LIMIT,
                    "utf8-payload-limit");
            return text;
        }
    }

    // Same meaningful-content predicate as the approved DOCX extractor.
    private static boolean meaningful(int cp) {
        if (cp == 0xFFFD) { return false; }
        if (Character.isLetterOrDigit(cp)) { return true; }
        return switch (Character.getType(cp)) {
            case Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION,
                 Character.END_PUNCTUATION, Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION,
                 Character.OTHER_PUNCTUATION, Character.MATH_SYMBOL, Character.CURRENCY_SYMBOL,
                 Character.MODIFIER_SYMBOL, Character.OTHER_SYMBOL -> true;
            default -> false;
        };
    }
}
