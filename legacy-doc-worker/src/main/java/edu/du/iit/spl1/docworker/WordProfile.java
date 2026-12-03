package edu.du.iit.spl1.docworker;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.poi.hwpf.HWPFDocument;
import org.apache.poi.hwpf.model.FieldsDocumentPart;
import org.apache.poi.hwpf.model.NoteType;
import org.apache.poi.hwpf.model.SubdocumentType;

final class WordProfile {
    static void checkStoriesAndPieces(HWPFDocument doc, int mainUnits) throws DocAdmission.Rejected {
        var fib = doc.getFileInformationBlock();
        long declared = 0;
        for (SubdocumentType type : SubdocumentType.ORDERED) {
            int length = fib.getSubdocumentTextStreamLength(type);
            DocAdmission.require(length >= 0, "negative-story-length");
            switch (type) {
                case MAIN -> DocAdmission.require(length == mainUnits, "main-fib-length-disagreement");
                case HEADER, FOOTNOTE -> { }
                default -> DocAdmission.require(length == 0, "unsupported-nonempty-story");
            }
            declared += length;
        }
        var text = doc.getText();
        long expected = declared == mainUnits ? declared : declared + 1;
        DocAdmission.require(expected == text.length() && text.charAt(text.length() - 1) == '\r',
                "story-layout-or-terminal");
        var pieces = doc.getTextTable().getTextPieces();
        DocAdmission.require(pieces.size() == 1, "multiple-text-pieces");
        var piece = pieces.getFirst();
        DocAdmission.require(piece.getStart() == 0 && piece.getEnd() == expected
                && piece.getPieceDescriptor().getPrm().getValue() == 0, "unsupported-piece-coverage-or-modifier");
        DocAdmission.require(doc.getOfficeDrawingsMain().getOfficeDrawings().isEmpty()
                && doc.getOfficeDrawingsHeaders().getOfficeDrawings().isEmpty(), "unsupported-drawing-anchors");
        DocAdmission.require(doc.getEndnotes().getNotesCount() == 0, "unsupported-endnote-reference");
    }

    static List<LogicalDoc.Marker> fieldMarkers(HWPFDocument doc, int mainUnits) throws DocAdmission.Rejected {
        var fib = doc.getFileInformationBlock();
        return RawFieldModel.decode(doc.getTableStream(), fib.getFieldsPlcfOffset(FieldsDocumentPart.MAIN),
                fib.getFieldsPlcfLength(FieldsDocumentPart.MAIN), mainUnits);
    }

    static Map<Integer, LogicalDoc.FieldSpan> fields(HWPFDocument doc) throws DocAdmission.Rejected {
        var fields = doc.getFields().getFields(FieldsDocumentPart.MAIN);
        Map<Integer, LogicalDoc.FieldSpan> result = new HashMap<>();
        for (var field : fields) {
            int separator = field.hasSeparator() ? field.getMarkSeparatorOffset() : -1;
            var span = new LogicalDoc.FieldSpan(separator, field.getMarkEndOffset(), field.getType(),
                    field.isNested());
            DocAdmission.require(result.put(field.getMarkStartOffset(), span) == null,
                    "duplicate-parsed-field");
            // Field.isHasSep() in POI 6.0.0 reads the nested bit. Verify raw bit 7 in RawFieldModel.
        }
        return result;
    }

    static Set<Integer> footnotes(HWPFDocument doc, int mainUnits) throws DocAdmission.Rejected {
        var fib = doc.getFileInformationBlock();
        var notes = doc.getFootnotes();
        int story = fib.getSubdocumentTextStreamLength(SubdocumentType.FOOTNOTE);
        int bytes = fib.getNotesDescriptorsSize(NoteType.FOOTNOTE);
        int textBytes = fib.getNotesTextPositionsSize(NoteType.FOOTNOTE);
        if (story == 0) {
            DocAdmission.require(notes.getNotesCount() == 0 && bytes == 0 && textBytes == 0, "orphan-footnote-data");
            return Set.of();
        }
        int count = plcCount(bytes, "invalid-footnote-plc-size");
        DocAdmission.require(count == notes.getNotesCount() && textBytes == (count + 2) * 4,
                "footnote-count-disagreement");
        var plc = slice(doc, fib.getNotesDescriptorsOffset(NoteType.FOOTNOTE), bytes);
        var locations = slice(doc, fib.getNotesTextPositionsOffset(NoteType.FOOTNOTE), textBytes);
        Set<Integer> anchors = new HashSet<>();
        int previous = -1, end = 0;
        for (int i = 0; i < count; i++) {
            int cp = plc.getInt(i * 4);
            int begin = locations.getInt(i * 4);
            int next = locations.getInt((i + 1) * 4);
            DocAdmission.require(cp > previous && cp < mainUnits && cp == notes.getNoteAnchorPosition(i)
                    && plc.getShort((count + 1) * 4 + i * 2) != 0, "unsupported-footnote-anchor");
            DocAdmission.require(begin == end && next > begin && next < story
                    && begin == notes.getNoteTextStartOffset(i) && next == notes.getNoteTextEndOffset(i),
                    "footnote-text-bounds");
            anchors.add(cp);
            previous = cp;
            end = next;
        }
        DocAdmission.require(end == story - 1, "footnote-story-terminal");
        return anchors;
    }

    private static int plcCount(int bytes, String message) throws DocAdmission.Rejected {
        DocAdmission.require(bytes >= 10 && (bytes - 4) % 6 == 0, message);
        return (bytes - 4) / 6;
    }

    private static ByteBuffer slice(HWPFDocument doc, int offset, int bytes) throws DocAdmission.Rejected {
        byte[] stream = doc.getTableStream();
        DocAdmission.require(offset > 0 && bytes > 0 && (long) offset + bytes <= stream.length,
                "plc-outside-table-stream");
        return ByteBuffer.wrap(stream, offset, bytes).slice().order(ByteOrder.LITTLE_ENDIAN);
    }
}