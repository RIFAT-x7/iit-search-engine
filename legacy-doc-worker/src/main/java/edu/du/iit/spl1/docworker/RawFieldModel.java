package edu.du.iit.spl1.docworker;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Main-story Plcfld decoding and reconciliation for the pinned HWPF implementation. */
final class RawFieldModel {
    static final int MAX_MARKERS = 1_536;
    private static final int HAS_SEPARATOR = 0x80;
    private static final int NESTED = 0x40;
    private static final int ZOMBIE_EMBED = 0x02;
    private static final int NO_POSITION = -1;
    private static final int MAX_DIAGNOSTIC_FIELDS = 12;

    static List<LogicalDoc.Marker> decode(byte[] table, int fc, int lcb, int mainUnits)
            throws DocAdmission.Rejected {
        if (lcb == 0) { return List.of(); } // The FIB offset is undefined for an absent PLC.
        long offset = Integer.toUnsignedLong(fc);
        long length = Integer.toUnsignedLong(lcb);
        DocAdmission.require(length >= 4 && (length - 4) % 6 == 0, "invalid-field-plc-size");
        long count = (length - 4) / 6;
        DocAdmission.require(count <= MAX_MARKERS, "field-marker-limit");
        // Keep the pinned library's nonzero-offset profile. It does not parse a PLC at zero.
        DocAdmission.require(offset > 0 && offset + length <= table.length, "plc-outside-table-stream");
        var plc = ByteBuffer.wrap(table, (int) offset, (int) length).slice().order(ByteOrder.LITTLE_ENDIAN);
        var markers = new ArrayList<LogicalDoc.Marker>((int) count);
        int previous = NO_POSITION;
        int descriptors = ((int) count + 1) * Integer.BYTES;
        for (int i = 0; i < count; i++) {
            long cp = Integer.toUnsignedLong(plc.getInt(i * Integer.BYTES));
            int control = plc.get(descriptors + i * 2) & 0x1F; // Ignore reserved fldch bits.
            int data = Byte.toUnsignedInt(plc.get(descriptors + i * 2 + 1));
            DocAdmission.require(cp > previous && cp < mainUnits
                    && control >= LogicalDoc.BEGIN && control <= LogicalDoc.END, "invalid-field-plc-entry");
            if (control == LogicalDoc.BEGIN) { checkType(data); }
            markers.add(new LogicalDoc.Marker((int) cp, control, data));
            previous = (int) cp;
        }
        // The value is undefined in MS-DOC beyond ordering. This profile also bounds it to the main story.
        long terminal = Integer.toUnsignedLong(plc.getInt((int) count * Integer.BYTES));
        DocAdmission.require(terminal > previous && terminal <= mainUnits, "invalid-field-plc-terminal");
        return markers;
    }

    private static void checkType(int type) throws DocAdmission.Rejected {
        // MS-DOC flt is sparse. XE, TC, RD, TA and PRIVATE have no admitted Plcfld type.
        // Their unlisted codes are rejected here and controls without matching PLC markers fail accept().
        // Embedded objects and control fields are also outside this profile.
        DocAdmission.require(type >= 1 && type <= 0x5F, "invalid-field-type");
        switch (type) {
            case 0x04, 0x09, 0x0B, 0x4A, 0x4C, 0x4D, 0x4E, 0x52, 0x56 ->
                    DocAdmission.require(false, "invalid-field-type");
            case 0x3A, 0x57, 0x5B -> DocAdmission.require(false, "unsupported-object-or-control-field");
            default -> { }
        }
    }

    private static final class Open {
        final int begin;
        final int type;
        final int parent;
        int separator = NO_POSITION;
        int nextChild = NO_POSITION;
        boolean childStartsResult;

        Open(int begin, int type, int parent) {
            this.begin = begin;
            this.type = type;
            this.parent = parent;
        }
    }

    private record Closed(Open open, int end, int endFlags) {
        boolean agrees(LogicalDoc.FieldSpan interpreted) {
            return interpreted.separator() == open.separator && interpreted.end() == end
                    && interpreted.type() == open.type && (interpreted.nested() == null
                    || interpreted.nested() == (open.parent != NO_POSITION));
        }
    }

    private final List<LogicalDoc.Marker> markers;
    private final ArrayDeque<Open> stack = new ArrayDeque<>();
    private final List<Closed> completed = new ArrayList<>();
    private int nextMarker;
    private int previousMarker = NO_POSITION;

    RawFieldModel(List<LogicalDoc.Marker> markers) throws DocAdmission.Rejected {
        DocAdmission.require(markers.size() <= MAX_MARKERS, "field-marker-limit");
        this.markers = markers;
    }

    boolean active() {
        return !stack.isEmpty();
    }

    void accept(int cp, char ch, boolean special) throws DocAdmission.Rejected {
        DocAdmission.require(special && nextMarker < markers.size(), "unknown-field-control");
        var marker = markers.get(nextMarker++);
        DocAdmission.require(marker.cp() == cp && marker.control() == ch, "field-plc-control-disagreement");
        DocAdmission.require(marker.data() >= 0 && marker.data() <= 255, "invalid-field-descriptor-data");
        if (ch == LogicalDoc.BEGIN) {
            checkType(marker.data());
            DocAdmission.require(stack.size() < LogicalDoc.FIELD_DEPTH, "field-depth");
            Open parent = stack.peek();
            if (parent != null && parent.nextChild == NO_POSITION
                    && (previousMarker == parent.begin || previousMarker == parent.separator)) {
                parent.nextChild = cp;
                parent.childStartsResult = previousMarker == parent.separator;
            }
            stack.push(new Open(cp, marker.data(), parent == null ? NO_POSITION : parent.begin));
        } else {
            DocAdmission.require(active(), "field-marker-without-begin");
            Open field = stack.element();
            if (ch == LogicalDoc.SEPARATOR) {
                DocAdmission.require(field.separator == NO_POSITION, "duplicate-field-separator");
                field.separator = cp;
            } else {
                int bits = marker.data();
                DocAdmission.require(((bits & HAS_SEPARATOR) != 0) == (field.separator != NO_POSITION)
                        && ((bits & NESTED) != 0) == (field.parent != NO_POSITION)
                        && (bits & ZOMBIE_EMBED) == 0, "contradictory-field-end-flags");
                completed.add(new Closed(stack.pop(), cp, bits));
            }
        }
        previousMarker = cp;
    }

    void finish(Map<Integer, LogicalDoc.FieldSpan> interpreted) throws DocAdmission.Rejected {
        DocAdmission.require(!active() && nextMarker == markers.size(), "unclosed-or-unmatched-field-metadata");
        Set<Integer> reconciled = new HashSet<>();
        int matched = 0;
        // Children close first. An omitted record must have a reconciled child witness,
        // so every omission chain necessarily terminates at a matching actual HWPF field.
        for (Closed field : completed) {
            Open raw = field.open();
            LogicalDoc.FieldSpan observed = interpreted.get(raw.begin);
            if (observed == null) {
                DocAdmission.require(raw.nextChild != NO_POSITION && reconciled.contains(raw.nextChild),
                        "field-model-disagreement");
            } else {
                DocAdmission.require(field.agrees(observed), "field-model-disagreement");
                matched++;
            }
            reconciled.add(raw.begin);
        }
        DocAdmission.require(matched == interpreted.size(), "field-model-disagreement");
        if (completed.isEmpty()) { return; }
        DocAdmission.log("field-model validated rawFields=" + completed.size() + " hwpfFields=" + matched
                + " permittedOmissions=" + (completed.size() - matched));
        for (int i = 0; i < Math.min(completed.size(), MAX_DIAGNOSTIC_FIELDS); i++) {
            Closed field = completed.get(i);
            Open raw = field.open();
            boolean exposed = interpreted.containsKey(raw.begin);
            String decision = "matched";
            if (!exposed) {
                decision = (raw.childStartsResult ? "pinned-separator-next-begin-omission"
                        : "pinned-next-begin-omission") + " child=" + raw.nextChild;
            }
            DocAdmission.log("field-model begin=" + raw.begin + " separator=" + raw.separator + " end=" + field.end()
                    + " type=" + raw.type + " parent=" + raw.parent + " rawEndFlags=0x%02X".formatted(field.endFlags())
                    + " decision=" + decision);
        }
    }
}