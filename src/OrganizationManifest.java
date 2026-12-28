import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.TreeMap;
import java.util.TreeSet;

/** Versioned, bounded store format. A relocation records the original's identity before its move. */
final class OrganizationManifest {
    static final String FILE = "organization";
    static final String INITIALIZED = "organization-initialized";
    static final String STAGED = "organization-next";
    static final String INTEGRITY_STAGED = "organization-integrity-next";
    static final String VISIBILITY_REQUIRED = "visibility-required";
    static final String COLLECTION_PROTECTION = ".iit-visibility-required";
    static final byte[] VISIBILITY_MARKER = {'I', 'I', 'T', 'V', 1};
    static final byte[] INITIALIZATION_V1 = {'I', 'I', 'T', 'O', 1};
    static final int MAX_MARKER_BYTES = 140;
    static final int MAX_BYTES = 12 * 1024 * 1024;
    private static final int MAGIC = 0x4949544f; // IITO
    private static final int LEGACY_VERSION = 1;
    private static final int INITIALIZED_VERSION = 2;
    private static final int INTEGRITY_VERSION = 3;
    static final int VISIBILITY_VERSION = 4;

    record Integrity(String current, String next) {
        byte[] encode() {
            return ("IITO2\n" + current + "\n" + (next == null ? "" : next + "\n"))
                    .getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        }

        static Integrity decode(byte[] bytes) throws IOException {
            if (bytes == null) { throw invalid(); }
            String marker = new String(bytes, java.nio.charset.StandardCharsets.US_ASCII);
            if (!marker.matches("IITO2\n[0-9a-f]{64}\n(?:[0-9a-f]{64}\n)?")) { throw invalid(); }
            String[] fields = marker.split("\n");
            return new Integrity(fields[1], fields.length == 3 ? fields[2] : null);
        }

        String expected(boolean hasStage) {
            // Atomic replacement consumes the staged file at the commit point.
            return next == null || hasStage ? current : next;
        }
    }

    static final class RecoveryException extends IOException {
        RecoveryException(IOException cause) {
            super("Organization recovery required. Stop the server and restore a verified matching collection backup "
                    + "before retrying. Keep the existing files for recovery. See the Phase 9D guide.", cause);
        }
    }

    record Relocation(String from, String to, String fingerprint) {}
    record State(DocumentOrganization organization, Relocation pending) {}
    static final State EMPTY = new State(DocumentOrganization.EMPTY, null);

    static byte[] encode(State state) throws IOException {
        return encode(state, state.organization().visibilityEnabled() ? VISIBILITY_VERSION : INTEGRITY_VERSION);
    }

    static byte[] bootstrap() throws IOException {
        return encode(EMPTY, LEGACY_VERSION);
    }

    private static byte[] encode(State state, int version) throws IOException {
        var buffer = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(buffer)) {
            out.writeInt(MAGIC);
            out.writeInt(version);
            var organization = state.organization();
            out.writeInt(organization.categories().size());
            for (var category : new TreeMap<>(organization.categories()).entrySet()) {
                out.writeUTF(category.getKey());
                out.writeUTF(category.getValue());
            }
            out.writeInt(organization.entries().size());
            for (var entry : new TreeMap<>(organization.entries()).entrySet()) {
                out.writeUTF(entry.getKey());
                out.writeUTF(entry.getValue().category());
                out.writeInt(entry.getValue().tags().size());
                for (String tag : entry.getValue().tags()) { out.writeUTF(tag); }
            }
            if (version == VISIBILITY_VERSION) {
                out.writeInt(organization.readerVisible().size());
                for (String name : new TreeSet<>(organization.readerVisible())) { out.writeUTF(name); }
            }
            var pending = state.pending();
            out.writeBoolean(pending != null);
            if (pending != null) {
                out.writeUTF(pending.from());
                out.writeUTF(pending.to() == null ? "" : pending.to());
                out.writeUTF(pending.fingerprint());
            }
        }
        if (buffer.size() > MAX_BYTES) { throw new IOException("Organization metadata exceeds its storage limit."); }
        return buffer.toByteArray();
    }

    static State decode(byte[] bytes, boolean initialized, boolean verified) throws IOException {
        if (bytes == null) { throw invalid(); }
        try (var in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            if (in.readInt() != MAGIC) { throw invalid(); }
            int version = in.readInt();
            if (version != VISIBILITY_VERSION && version != INTEGRITY_VERSION
                    && version != INITIALIZED_VERSION && version != LEGACY_VERSION) {
                throw new IOException("Unsupported organization metadata version.");
            }
            if (version >= INTEGRITY_VERSION && !verified) {
                throw new IOException("Organization integrity record is missing.");
            }
            if (version == INITIALIZED_VERSION && !initialized) {
                throw new IOException("Organization initialization marker is missing.");
            }
            var categories = new LinkedHashMap<String, String>();
            var labels = new HashSet<String>();
            int categoryCount = count(in, DocumentOrganization.MAX_CATEGORIES);
            for (int i = 0; i < categoryCount; i++) {
                String id = in.readUTF();
                String name = in.readUTF();
                if ((!id.equals(DocumentOrganization.DEFAULT)
                        && !id.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}"))
                        || !name.equals(DocumentOrganization.label(name, DocumentOrganization.CATEGORY_LENGTH))
                        || categories.putIfAbsent(id, name) != null || !labels.add(DocumentOrganization.key(name))) {
                    throw invalid();
                }
            }
            if (!DocumentOrganization.DEFAULT_NAME.equals(categories.get(DocumentOrganization.DEFAULT))) { throw invalid(); }
            var entries = new LinkedHashMap<String, DocumentOrganization.Entry>();
            int entryCount = count(in, DocumentOrganization.MAX_ENTRIES);
            for (int i = 0; i < entryCount; i++) {
                String filename = in.readUTF();
                String category = in.readUTF();
                var tags = new ArrayList<String>();
                var keys = new HashSet<String>();
                int tagCount = count(in, DocumentOrganization.MAX_TAGS);
                for (int t = 0; t < tagCount; t++) {
                    String tag = in.readUTF();
                    if (!tag.equals(DocumentOrganization.label(tag, DocumentOrganization.TAG_LENGTH))
                            || !keys.add(DocumentOrganization.key(tag))) { throw invalid(); }
                    tags.add(tag);
                }
                var entry = new DocumentOrganization.Entry(category, tags);
                if (!categories.containsKey(category) || entry.equals(DocumentOrganization.UNASSIGNED)
                        || entries.putIfAbsent(filename, entry) != null) { throw invalid(); }
            }
            var grants = new HashSet<String>();
            if (version == VISIBILITY_VERSION) {
                int grantCount = count(in, DocumentOrganization.MAX_ENTRIES);
                for (int i = 0; i < grantCount; i++) {
                    if (!grants.add(in.readUTF())) { throw invalid(); }
                }
            }
            Relocation pending = null;
            int flag = in.readUnsignedByte();
            if (flag == 1) {
                String from = in.readUTF(), to = in.readUTF(), fingerprint = in.readUTF();
                if (!fingerprint.matches("[0-9a-f]{64}") || entries.containsKey(to) || grants.contains(to)) { throw invalid(); }
                pending = new Relocation(from, to.isEmpty() ? null : to, fingerprint);
            } else if (flag != 0) { throw invalid(); }
            if (in.read() != -1) { throw invalid(); }
            return new State(new DocumentOrganization(categories, entries, version == VISIBILITY_VERSION, grants), pending);
        } catch (IllegalArgumentException invalidLabel) {
            throw new IOException("Invalid organization metadata.", invalidLabel);
        }
    }

    private static int count(DataInputStream in, int maximum) throws IOException {
        int count = in.readInt();
        if (count < 0 || count > maximum) { throw invalid(); }
        return count;
    }

    private static IOException invalid() { return new IOException("Invalid organization metadata."); }
}
