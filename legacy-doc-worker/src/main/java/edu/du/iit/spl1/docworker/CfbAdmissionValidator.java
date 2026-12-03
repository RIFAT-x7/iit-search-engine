package edu.du.iit.spl1.docworker;

import edu.du.iit.spl1.docworker.protocol.Frame;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Bounded admission for flat, version 3 Word containers. Does not build a filesystem. */
final class CfbAdmissionValidator {
    private static final int SECTOR = 512;
    private static final int MINI = 64;
    private static final int CUTOFF = 4096;
    private static final int FREE = -1, END = -2, FAT = -3, NONE = -1;
    private static final int ENTRIES_PER_FAT = SECTOR / Integer.BYTES;
    private static final int DIRECTORY_ENTRY = 128;
    private static final int STREAM = 2, ROOT = 5, BLACK = 1;
    private static final Set<String> STREAM_NAMES = Set.of("WordDocument", "0Table", "1Table", "Data",
            "\u0001CompObj", "\u0005SummaryInformation", "\u0005DocumentSummaryInformation");

    record Inventory(Map<String, Integer> streams, String selectedTable) {
        Inventory {
            streams = Map.copyOf(streams);
        }
    }

    private record Entry(String name, int type, int color, int left, int right, int child, int first, int size) {}

    private final FileChannel channel;
    private final int sectors;
    private final ByteBuffer sector = ByteBuffer.allocate(SECTOR).order(ByteOrder.LITTLE_ENDIAN);
    private final boolean[] physicalOwned;

    private CfbAdmissionValidator(FileChannel channel) throws IOException, DocAdmission.Rejected {
        this.channel = channel;
        long bytes = channel.size();
        DocAdmission.require(bytes > 0 && bytes <= Frame.MAX_INPUT, Frame.Status.INPUT_LIMIT, "staged-length");
        require(bytes >= 3L * SECTOR && bytes % SECTOR == 0, "file-alignment");
        sectors = Math.toIntExact(bytes / SECTOR - 1);
        physicalOwned = new boolean[sectors];
    }

    static Inventory inspect(FileChannel channel) throws IOException, DocAdmission.Rejected {
        return new CfbAdmissionValidator(channel).read();
    }

    private Inventory read() throws IOException, DocAdmission.Rejected {
        ByteBuffer header = readAt(0);
        require(header.getLong(0) == 0xE11AB1A1E011CFD0L, "signature");
        require(word(header, 24) == 0x003E && word(header, 26) == 3
                && word(header, 28) == 0xFFFE && word(header, 30) == 9 && word(header, 32) == 6,
                "version-byte-order-or-shift");
        require(header.getLong(8) == 0 && header.getLong(16) == 0 && word(header, 34) == 0
                && header.getInt(36) == 0 && header.getInt(40) == 0 && header.getInt(56) == CUTOFF,
                "fixed-header-fields");
        int directoryFirst = header.getInt(48);
        int miniFirst = header.getInt(60);
        long fatCount = uint(header, 44), miniCount = uint(header, 64);
        require(fatCount > 0 && fatCount <= 109 && fatCount * ENTRIES_PER_FAT >= sectors
                && fatCount + miniCount + 1 <= sectors, "allocation-counts");
        require(inRange(directoryFirst, sectors) && (miniCount == 0 ? miniFirst == END : inRange(miniFirst, sectors)),
                "metadata-chain-start");
        require(header.getInt(68) == END && header.getInt(72) == 0, "external-difat");

        List<Integer> fatSectors = new ArrayList<>((int) fatCount);
        for (int i = 0; i < 109; i++) {
            int id = header.getInt(76 + i * Integer.BYTES);
            if (i < fatCount) {
                claim(id, physicalOwned, "fat-membership");
                fatSectors.add(id);
            } else {
                require(id == FREE, "unused-difat-entry");
            }
        }
        int[] fat = allocation(fatSectors);
        for (int i = 0; i < fat.length; i++) {
            if (i >= sectors) {
                require(fat[i] == FREE, "fat-padding");
            } else if (physicalOwned[i]) {
                require(fat[i] == FAT, "fat-sector-marker");
            } else {
                require(fat[i] == FREE || fat[i] == END || inRange(fat[i], sectors), "fat-entry");
            }
        }

        List<Integer> directory = chain(directoryFirst, -1, fat, physicalOwned, "directory-chain");
        List<Integer> miniFatSectors = chain(miniFirst, (int) miniCount, fat, physicalOwned, "mini-fat-chain");
        List<Entry> entries = readDirectory(directory);
        Entry root = entries.getFirst();
        require(root != null && root.type == ROOT && root.name.equals("Root Entry")
                && root.left == NONE && root.right == NONE, "root-entry");
        require(root.size % MINI == 0 && (root.size == 0) == miniFatSectors.isEmpty(), "mini-stream-envelope");
        List<Integer> rootChain = chain(root.first, blocks(root.size, SECTOR), fat, physicalOwned, "root-mini-stream");
        int[] miniFat = allocation(miniFatSectors);
        boolean[] miniOwned = new boolean[root.size / MINI];
        require(miniOwned.length <= miniFat.length, "mini-fat-coverage");
        for (int i = 0; i < miniFat.length; i++) {
            int next = miniFat[i];
            require(next == FREE || (i < miniOwned.length && (next == END || inRange(next, miniOwned.length))),
                    "mini-fat-entry");
        }

        Map<String, Entry> streams = new LinkedHashMap<>();
        boolean[] visited = new boolean[entries.size()];
        visit(root.child, null, null, false, entries, visited, streams);
        for (int i = 1; i < entries.size(); i++) {
            require(entries.get(i) == null || visited[i], "unreachable-directory-entry");
        }
        Map<String, Integer> inventory = new LinkedHashMap<>();
        for (Entry stream : streams.values()) {
            inventory.put(stream.name, stream.size);
            if (stream.size < CUTOFF) {
                chain(stream.first, blocks(stream.size, MINI), miniFat, miniOwned, "mini-stream-chain");
            } else {
                chain(stream.first, blocks(stream.size, SECTOR), fat, physicalOwned, "regular-stream-chain");
            }
        }
        verifyOwnership(fat, physicalOwned, "orphan-physical-allocation");
        verifyOwnership(miniFat, miniOwned, "orphan-mini-allocation");

        Entry word = streams.get("WordDocument");
        require(word != null && word.size >= 12, "missing-or-short-word-stream");
        int first = word.size >= CUTOFF ? word.first : rootChain.get(word.first / (SECTOR / MINI));
        int within = word.size >= CUTOFF ? 0 : (word.first % (SECTOR / MINI)) * MINI;
        String selected = (word(readSector(first), within + 10) & 0x0200) == 0 ? "0Table" : "1Table";
        require(inventory.getOrDefault(selected, 0) > 0, "missing-or-empty-selected-table");
        return new Inventory(inventory, selected);
    }

    private List<Entry> readDirectory(List<Integer> chain) throws IOException, DocAdmission.Rejected {
        require(!chain.isEmpty(), "missing-directory");
        List<Entry> entries = new ArrayList<>(Math.multiplyExact(chain.size(), SECTOR / DIRECTORY_ENTRY));
        for (int id : chain) {
            ByteBuffer data = readSector(id);
            for (int p = 0; p < SECTOR; p += DIRECTORY_ENTRY) {
                int type = Byte.toUnsignedInt(data.get(p + 66));
                int left = data.getInt(p + 68), right = data.getInt(p + 72), child = data.getInt(p + 76);
                if (type == 0) {
                    require(left == NONE && right == NONE && child == NONE, "unused-directory-pointers");
                    for (int i = 0; i < DIRECTORY_ENTRY; i++) {
                        if (i < 68 || i >= 80) {
                            require(data.get(p + i) == 0, "unused-directory-entry");
                        }
                    }
                    entries.add(null);
                    continue;
                }
                require(type == (entries.isEmpty() ? ROOT : STREAM), "directory-object-type");
                int color = Byte.toUnsignedInt(data.get(p + 67));
                require(color <= BLACK && (type != STREAM || child == NONE), "directory-color-or-child");
                String name = name(data, p);
                if (type == STREAM) {
                    require(STREAM_NAMES.contains(name), "unsupported-stream-name");
                }
                // A zero high DWORD retains the restricted modern-producer v3 profile.
                long size = uint(data, p + 120);
                require(data.getInt(p + 124) == 0 && size <= (long) sectors * SECTOR, "directory-stream-size");
                entries.add(new Entry(name, type, color, left, right, child, data.getInt(p + 116), (int) size));
            }
        }
        return entries;
    }

    private static String name(ByteBuffer data, int offset) throws DocAdmission.Rejected {
        int length = word(data, offset + 64);
        require(length >= 4 && length <= 64 && (length & 1) == 0
                && word(data, offset + length - 2) == 0, "directory-name-length-or-terminator");
        String value;
        try {
            value = StandardCharsets.UTF_16LE.newDecoder().decode(data.slice(offset, length - 2)).toString();
        } catch (CharacterCodingException e) {
            throw new DocAdmission.Rejected(Frame.Status.INVALID_INPUT);
        }
        require(value.chars().noneMatch(c -> c == 0 || c == '/' || c == '\\' || c == ':' || c == '!'),
                "directory-name-character");
        return value;
    }

    private static void visit(int id, String lower, String upper, boolean parentRed, List<Entry> entries,
                              boolean[] visited, Map<String, Entry> streams) throws DocAdmission.Rejected {
        if (id == NONE) {
            return;
        }
        require(id > 0 && id < entries.size() && !visited[id] && entries.get(id) != null, "directory-reference");
        Entry entry = entries.get(id);
        String name = entry.name;
        require((lower == null || compare(lower, name) < 0) && (upper == null || compare(name, upper) < 0),
                "directory-order-or-duplicate");
        require(!parentRed || entry.color == BLACK, "directory-consecutive-red");
        require(streams.putIfAbsent(name, entry) == null, "duplicate-stream");
        visited[id] = true;
        // Exact admitted names bound recursion to seven levels. All admitted names use ASCII case mapping.
        visit(entry.left, lower, name, entry.color != BLACK, entries, visited, streams);
        visit(entry.right, name, upper, entry.color != BLACK, entries, visited, streams);
    }

    private static int compare(String a, String b) {
        int byLength = Integer.compare(a.length(), b.length());
        return byLength != 0 ? byLength : a.compareToIgnoreCase(b);
    }

    private int[] allocation(List<Integer> chain) throws IOException, DocAdmission.Rejected {
        int[] next = new int[Math.multiplyExact(chain.size(), ENTRIES_PER_FAT)];
        int cursor = 0;
        for (int id : chain) {
            ByteBuffer data = readSector(id);
            for (int i = 0; i < ENTRIES_PER_FAT; i++) {
                next[cursor++] = data.getInt();
            }
        }
        return next;
    }

    private static List<Integer> chain(int id, int expected, int[] next, boolean[] owned, String reason)
            throws DocAdmission.Rejected {
        List<Integer> chain = new ArrayList<>();
        while (id != END) {
            require(expected < 0 || chain.size() < expected, reason + "-long");
            claim(id, owned, reason);
            chain.add(id);
            id = next[id];
        }
        require(expected < 0 || chain.size() == expected, reason + "-short");
        return chain;
    }

    private static void verifyOwnership(int[] next, boolean[] owned, String reason) throws DocAdmission.Rejected {
        for (int i = 0; i < owned.length; i++) {
            require(owned[i] == (next[i] != FREE), reason);
        }
    }

    private ByteBuffer readSector(int id) throws IOException, DocAdmission.Rejected {
        require(inRange(id, sectors), "sector-outside-file");
        return readAt(Math.multiplyExact((long) id + 1, SECTOR));
    }

    private ByteBuffer readAt(long offset) throws IOException, DocAdmission.Rejected {
        sector.clear();
        while (sector.hasRemaining()) {
            int count = channel.read(sector, Math.addExact(offset, sector.position()));
            require(count > 0, "short-sector-read");
        }
        return sector.flip();
    }

    private static int blocks(int size, int blockSize) {
        return Math.toIntExact(((long) size + blockSize - 1) / blockSize);
    }

    private static void claim(int id, boolean[] owned, String reason) throws DocAdmission.Rejected {
        require(inRange(id, owned.length) && !owned[id], reason + "-ownership");
        owned[id] = true;
    }

    private static boolean inRange(int id, int limit) {
        return id >= 0 && id < limit;
    }

    private static int word(ByteBuffer b, int p) {
        return Short.toUnsignedInt(b.getShort(p));
    }

    private static long uint(ByteBuffer b, int p) {
        return Integer.toUnsignedLong(b.getInt(p));
    }

    private static void require(boolean test, String reason) throws DocAdmission.Rejected {
        if (!test) {
            DocAdmission.require(false, "cfb-" + reason);
        }
    }
}
