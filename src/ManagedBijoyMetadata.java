import edu.du.iit.spl1.bijoy.SutonnyMjConverter;
import edu.du.iit.spl1.docworker.protocol.BijoyRequest;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;

/** Private managed-store metadata and a single pending original-file update. */
final class ManagedBijoyMetadata {
    static final int MAX_BYTES = 256 * 1024;
    private static final int MAGIC = 0x49425431; // IBT1
    private static final int MAX_DOCUMENTS = DocumentStore.MAX_MIXED_DOCUMENTS;
    private static final String DOCX_MODE = "explicit-groups";
    private static final String DOC_MODE = "explicit-ranges";
    private static final String ENCODING = "bijoy-2000";

    sealed interface Selection permits DocxBijoySelection.Selection, DocSelection {
        DocumentFormat format();
    }

    record DocSelection(BijoyRequest.Selection ranges, String converterVersion, String mappingVersion)
            implements Selection {
        DocSelection {
            if (!BijoyRequest.CONVERTER_VERSION.equals(converterVersion)
                    || !SutonnyMjConverter.MAPPING_VERSION.equals(mappingVersion)) {
                throw new IllegalArgumentException("Incompatible DOC converter or mapping version.");
            }
            BijoyRequest.convert(ranges);
        }

        DocSelection(BijoyRequest.Selection ranges) {
            this(ranges, BijoyRequest.CONVERTER_VERSION, SutonnyMjConverter.MAPPING_VERSION);
        }

        @Override
        public DocumentFormat format() { return DocumentFormat.DOC; }
    }

    record Pending(String name, String before, String after, Selection selection) {}

    record State(Map<String, Selection> settings, Pending pending) {
        State { settings = Map.copyOf(settings); }

        State settle(boolean applied) {
            if (!applied) { return new State(settings, null); }
            var next = new TreeMap<>(settings);
            if (pending.selection() == null) { next.remove(pending.name()); }
            else { next.put(pending.name(), pending.selection()); }
            return new State(next, null);
        }
    }

    static State empty() { return new State(Map.of(), null); }

    static String fingerprint(byte[] bytes) {
        if (bytes == null) { return ""; }
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    static byte[] encode(State state) throws IOException {
        if (state.settings().size() > MAX_DOCUMENTS) { throw new DocumentStore.CollectionLimitException("Too many managed Bijoy entries."); }
        var buffer = new ByteArrayOutputStream();
        try (var output = new DataOutputStream(buffer)) {
            output.writeInt(MAGIC);
            output.writeShort(state.settings().size());
            for (var entry : new TreeMap<>(state.settings()).entrySet()) {
                output.writeUTF(entry.getKey());
                writeSelection(output, entry.getValue());
                checkEncodedSize(buffer.size());
            }
            output.writeBoolean(state.pending() != null);
            if (state.pending() != null) {
                Pending pending = state.pending();
                output.writeUTF(pending.name());
                output.writeUTF(pending.before());
                output.writeUTF(pending.after());
                output.writeBoolean(pending.selection() != null);
                if (pending.selection() != null) { writeSelection(output, pending.selection()); }
            }
        }
        checkEncodedSize(buffer.size());
        return buffer.toByteArray();
    }

    private static void checkEncodedSize(int size) throws DocumentStore.CollectionLimitException {
        if (size > MAX_BYTES) {
            throw new DocumentStore.CollectionLimitException("Managed Bijoy metadata is too large.");
        }
    }

    static State decode(byte[] bytes) throws IOException {
        if (bytes == null || bytes.length > MAX_BYTES) { throw new IOException("Invalid managed Bijoy metadata size."); }
        try (var input = new DataInputStream(new ByteArrayInputStream(bytes))) {
            if (input.readInt() != MAGIC) { throw new IOException("Unsupported managed Bijoy metadata version."); }
            int count = input.readUnsignedShort();
            if (count > MAX_DOCUMENTS) { throw new IOException("Too many managed Bijoy entries."); }
            var settings = new TreeMap<String, Selection>();
            for (int i = 0; i < count; i++) {
                if (settings.putIfAbsent(input.readUTF(), readSelection(input)) != null) {
                    throw new IOException("Duplicate managed Bijoy entry.");
                }
            }
            Pending pending = null;
            if (readFlag(input)) {
                String name = input.readUTF();
                String before = readFingerprint(input);
                String after = readFingerprint(input);
                var selection = readFlag(input) ? readSelection(input) : null;
                if ((before.isEmpty() && after.isEmpty()) || (before.isEmpty() && settings.containsKey(name))
                        || (after.isEmpty() && selection != null)
                        || (!settings.containsKey(name) && selection == null)) {
                    throw new IOException("Invalid managed Bijoy transaction.");
                }
                pending = new Pending(name, before, after, selection);
            }
            if (input.read() != -1) { throw new IOException("Trailing managed Bijoy metadata."); }
            return new State(settings, pending);
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Invalid or incompatible managed Bijoy settings.", invalid);
        }
    }

    private static void writeSelection(DataOutputStream output, Selection selection) throws IOException {
        switch (selection) {
            case DocxBijoySelection.Selection docx -> {
                output.writeUTF(DOCX_MODE);
                output.writeUTF(ENCODING);
                output.writeUTF(docx.converterVersion());
                output.writeUTF(docx.binding());
                output.writeShort(docx.groups().size());
                for (int group : docx.groups()) { output.writeShort(group); }
            }
            case DocSelection doc -> {
                output.writeUTF(DOC_MODE);
                output.writeUTF(ENCODING);
                output.writeUTF(doc.format().name());
                output.writeUTF(doc.converterVersion());
                output.writeUTF(doc.mappingVersion());
                output.writeUTF(doc.ranges().binding());
                output.writeShort(doc.ranges().groups().size());
                for (var range : doc.ranges().groups()) {
                    output.writeInt(range.start());
                    output.writeInt(range.end());
                }
            }
        }
    }

    private static Selection readSelection(DataInputStream input) throws IOException {
        String mode = input.readUTF();
        if (!ENCODING.equals(input.readUTF())) { throw new IOException("Unsupported managed Bijoy encoding."); }
        return switch (mode) {
            case DOCX_MODE -> readDocxSelection(input);
            case DOC_MODE -> readDocSelection(input);
            default -> throw new IOException("Unsupported managed Bijoy conversion mode.");
        };
    }

    private static DocxBijoySelection.Selection readDocxSelection(DataInputStream input) throws IOException {
        String version = input.readUTF();
        String binding = input.readUTF();
        int count = input.readUnsignedShort();
        if (count < 1 || count > DocxBijoySelection.MAX_GROUPS) {
            throw new IOException("Invalid managed Bijoy group count.");
        }
        var groups = new ArrayList<Integer>(count);
        for (int i = 0; i < count; i++) { groups.add(input.readUnsignedShort()); }
        return new DocxBijoySelection.Selection(binding, version, groups);
    }

    private static DocSelection readDocSelection(DataInputStream input) throws IOException {
        if (!DocumentFormat.DOC.name().equals(input.readUTF())) {
            throw new IOException("Invalid managed Bijoy range format.");
        }
        String converter = input.readUTF();
        String mapping = input.readUTF();
        String binding = input.readUTF();
        int count = input.readUnsignedShort();
        if (count < 1 || count > BijoyRequest.MAX_GROUPS) {
            throw new IOException("Invalid managed Bijoy range count.");
        }
        var ranges = new ArrayList<BijoyRequest.Group>(count);
        for (int i = 0; i < count; i++) {
            ranges.add(new BijoyRequest.Group(input.readInt(), input.readInt()));
        }
        return new DocSelection(new BijoyRequest.Selection(binding, ranges), converter, mapping);
    }

    private static boolean readFlag(DataInputStream input) throws IOException {
        int flag = input.readUnsignedByte();
        if (flag > 1) { throw new IOException("Invalid managed Bijoy flag."); }
        return flag == 1;
    }

    private static String readFingerprint(DataInputStream input) throws IOException {
        String value = input.readUTF();
        if (!value.isEmpty() && !value.matches("[0-9a-f]{64}")) {
            throw new IOException("Invalid managed original fingerprint.");
        }
        return value;
    }
}
