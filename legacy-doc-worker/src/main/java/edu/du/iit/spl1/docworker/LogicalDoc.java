package edu.du.iit.spl1.docworker;

import edu.du.iit.spl1.docworker.protocol.Frame;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class LogicalDoc {
    static final int HIDDEN = 1, INSERTED = 2, DELETED = 4, SPECIAL = 8;
    static final int REVISED = INSERTED | DELETED;
    static final int EXCLUDED = HIDDEN | REVISED;
    static final char BEGIN = 0x13, SEPARATOR = 0x14, END = 0x15, CELL = 0x07;
    static final int FIELD_DEPTH = 32;
    record Run(int start, int end, int flags) {}
    record Marker(int cp, int control, int data) {}
    record FieldSpan(int separator, int end, int type, Boolean nested) {
        // Historical logical fixtures supply just the interpreted positions and type.
        FieldSpan(int separator, int end, int type) {
            this(separator, end, type, null);
        }
    }

    private final String raw;
    private final byte[] flags;
    private final boolean[] suppressed;

    LogicalDoc(String raw, List<Run> runs, List<Marker> markers, Map<Integer, FieldSpan> metadata,
               Set<Integer> footnotes) throws DocAdmission.Rejected {
        this.raw = raw;
        flags = runCoverage(raw.length(), runs);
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
        return new Renderer();
    }

    final class Renderer {
        private final Sink sink = new Sink();
        private int cursor;
        private boolean anyBlock;
        private boolean bodyOpen;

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
                    sink.write(ch == 0x0B || ch == 0x85 || ch == 0x2028 || ch == 0x2029 ? '\n' : ch);
                }
            }
            cursor = end;
        }

        String finish() throws DocAdmission.Rejected, IOException {
            DocAdmission.require(cursor == raw.length() && !bodyOpen, "unclosed-paragraph-or-incomplete-ownership");
            return sink.finish();
        }
    }

    static final class Sink {
        private final StringBuilder value = new StringBuilder();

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