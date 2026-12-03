package edu.du.iit.spl1.docworker;

import edu.du.iit.spl1.docworker.protocol.Frame;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Map;
import org.apache.poi.poifs.filesystem.DirectoryNode;
import org.apache.poi.poifs.filesystem.DocumentEntry;
import org.apache.poi.poifs.filesystem.DocumentInputStream;
import org.apache.poi.poifs.filesystem.Entry;

final class DocAdmission {
    private static final int FIB_PREFIX = 2_048;
    private static final int FIB_PAIR_COUNT_OFFSET = 152;
    private static final int MAIN_STORY_LENGTH_OFFSET = 76;
    private static final Map<Integer, FibLayout> SUPPORTED = Map.of(
            0x00C1, new FibLayout(0x5D, 0), 0x00D9, new FibLayout(0x6C, 2),
            0x0101, new FibLayout(0x88, 2), 0x010C, new FibLayout(0xA4, 2),
            0x0112, new FibLayout(0xB7, 5));

    private record FibLayout(int pairs, int extensionWords) {}
    record Fib(int mainUnits) {}

    static Fib inspectRoot(DirectoryNode root, CfbAdmissionValidator.Inventory admitted) throws IOException, Rejected {
        Map<String, Integer> lengths = new java.util.HashMap<>();
        for (Entry entry : root) {
            require(entry instanceof DocumentEntry, "poifs-inventory-type");
            DocumentEntry stream = (DocumentEntry) entry;
            require(lengths.putIfAbsent(stream.getName(), stream.getSize()) == null, "poifs-inventory-duplicate");
        }
        require(lengths.equals(admitted.streams()), "poifs-inventory-disagreement");
        byte[] prefix;
        try (DocumentInputStream input = root.createDocumentInputStream("WordDocument")) {
            int count = Math.min(lengths.get("WordDocument"), FIB_PREFIX);
            prefix = input.readNBytes(count);
            require(prefix.length == count, "poifs-short-word-stream");
        }

        ByteBuffer fib = ByteBuffer.wrap(prefix).order(ByteOrder.LITTLE_ENDIAN);
        require(prefix.length >= 32, "short-fib-base");
        int id = word(fib, 0);
        int baseVersion = word(fib, 2);
        int flags = word(fib, 10);
        String table = (flags & 0x0200) == 0 ? "0Table" : "1Table";
        log("fib identifier=0x%04X baseVersion=0x%04X flags=0x%04X selected=%s".formatted(id, baseVersion, flags, table));
        require(id == 0xA5EC && SUPPORTED.containsKey(baseVersion), "unsupported-fib-base");
        require((flags & 0x8100) == 0 && fib.getInt(14) == 0, "encrypted-or-obfuscated");
        require((flags & 0x0003) == 0, "template-or-glossary");
        require(table.equals(admitted.selectedTable()) && lengths.getOrDefault(table, 0) > 0,
                "missing-or-empty-selected-table");

        require(prefix.length >= FIB_PAIR_COUNT_OFFSET + 2 && word(fib, 32) == 14
                && word(fib, 62) == 22, "unsupported-fib-fixed-counts");
        int pairCount = word(fib, FIB_PAIR_COUNT_OFFSET);
        int extensionAt = FIB_PAIR_COUNT_OFFSET + 2 + 8 * pairCount;
        require(extensionAt + 2 <= prefix.length, "fib-pairs-outside-bounded-prefix");
        int extensionWords = word(fib, extensionAt);
        require(extensionAt + 2 + 2 * extensionWords <= prefix.length, "fib-extension-outside-bounded-prefix");
        int version = extensionWords == 0 ? baseVersion : word(fib, extensionAt + 2);
        FibLayout layout = SUPPORTED.get(version);
        int mainUnits = fib.getInt(MAIN_STORY_LENGTH_OFFSET);
        log("fib effectiveVersion=0x%04X pairs=%d extensionWords=%d mainUnits=%d"
                .formatted(version, pairCount, extensionWords, mainUnits));
        require(layout != null && layout.pairs() == pairCount && layout.extensionWords() == extensionWords,
                "unsupported-effective-fib-layout");
        // One structural final paragraph marker is omitted from canonical output.
        require(mainUnits <= Frame.MAX_UNITS + 1, Frame.Status.OUTPUT_LIMIT, "main-story-length-limit");
        require(mainUnits > 0, "missing-main-story");
        int tableSize = lengths.get(table);
        // MS-DOC FibRgFcLcb97 indices for styles, section/page descriptors, field PLCs, and Clx.
        for (int pair : new int[]{1, 6, 12, 13, 16, 17, 18, 19, 20, 33}) {
            int at = FIB_PAIR_COUNT_OFFSET + 2 + 8 * pair;
            long offset = Integer.toUnsignedLong(fib.getInt(at));
            long bytes = Integer.toUnsignedLong(fib.getInt(at + 4));
            require(bytes == 0 || offset + bytes <= tableSize, "fib-table-range-" + pair);
            if (pair >= 16 && pair <= 20 && bytes != 0) {
                require(offset != 0 && bytes >= 4 && (bytes - 4) % 6 == 0
                        && (bytes - 4) / 6 <= RawFieldModel.MAX_MARKERS, "fib-field-plc-envelope");
            }
            if (pair == 33) {
                require(bytes > 0, "fib-missing-clx");
            }
        }
        return new Fib(mainUnits);
    }

    private static int word(ByteBuffer bytes, int offset) {
        return Short.toUnsignedInt(bytes.getShort(offset));
    }

    static void require(boolean test, String reason) throws Rejected {
        require(test, Frame.Status.INVALID_INPUT, reason);
    }

    static void require(boolean test, Frame.Status category, String reason) throws Rejected {
        if (!test) {
            log("rejected stage=" + reason);
            throw new Rejected(category);
        }
    }

    static void log(String message) {
        System.err.println(message);
    }

    static final class Rejected extends Exception {
        final Frame.Status status;

        Rejected(Frame.Status status) {
            this.status = status;
        }
    }
}
