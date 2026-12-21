import edu.du.iit.spl1.bijoy.SutonnyMjConverter;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/**
 * Discovery and explicit document-bound group selection for Bijoy 2000 DOCX text.
 */
final class DocxBijoySelection {
    static final int MAX_GROUPS = 512;
    static final String CONVERTER_VERSION = SutonnyMjConverter.MAPPING_VERSION;
    private static final byte[] DOMAIN = ("IIT-DOCX-BIJOY-2000-" + CONVERTER_VERSION)
            .getBytes(StandardCharsets.US_ASCII);

    record Discovery(String binding, List<String> groups) {
        Discovery { groups = List.copyOf(groups); }
    }

    record Selection(String binding, String converterVersion, List<Integer> groups)
            implements ManagedBijoyMetadata.Selection {
        Selection {
            if (binding == null || !binding.matches("[0-9a-f]{64}")
                    || !CONVERTER_VERSION.equals(converterVersion) || groups == null || groups.isEmpty()
                    || groups.size() > MAX_GROUPS) {
                throw new IllegalArgumentException("Invalid DOCX conversion selection");
            }
            groups = List.copyOf(groups);
            int previous = -1;
            for (int group : groups) {
                if (group <= previous || group >= MAX_GROUPS) {
                    throw new IllegalArgumentException("DOCX groups must be ordered and unique");
                }
                previous = group;
            }
        }

        @Override
        public DocumentFormat format() { return DocumentFormat.DOCX; }
    }

    static Discovery discover(byte[] document) throws IOException {
        byte[] snapshot = Objects.requireNonNull(document).clone();
        var groups = new ArrayList<String>();
        String original = DocxTextExtractor.extract(snapshot, DocxTextExtractor.LegacyConversion.bijoy2000(group -> {
            // Retain at most one extra group to detect overflow without changing extraction.
            if (groups.size() <= MAX_GROUPS) { groups.add(group); }
            return false;
        }));
        if (groups.size() > MAX_GROUPS) {
            throw new DocumentExtractionException(DocumentExtractionException.Reason.DOCX_CANDIDATE_LIMIT);
        }
        var digest = digest();
        digest.update(DOMAIN);
        digest.update(ByteBuffer.allocate(4).putInt(snapshot.length).array());
        digest.update(snapshot);
        add(digest, original);
        for (String group : groups) { add(digest, group); }
        return new Discovery(HexFormat.of().formatHex(digest.digest()), groups);
    }

    static String extract(byte[] document, Selection selection) throws IOException {
        byte[] snapshot = Objects.requireNonNull(document).clone();
        Objects.requireNonNull(selection);
        Discovery discovery = discover(snapshot);
        if (!discovery.binding().equals(selection.binding())
                || selection.groups().getLast() >= discovery.groups().size()) {
            throw new IllegalArgumentException("Stale or ineligible DOCX selection");
        }
        int[] position = {0};
        String text = DocxTextExtractor.extract(snapshot, DocxTextExtractor.LegacyConversion.bijoy2000(group -> {
            int index = position[0]++;
            if (index >= discovery.groups().size() || !group.equals(discovery.groups().get(index))) {
                throw new IllegalArgumentException("DOCX extraction groups changed");
            }
            return java.util.Collections.binarySearch(selection.groups(), index) >= 0;
        }));
        if (position[0] != discovery.groups().size()) { throw new IOException("DOCX extraction groups changed"); }
        return text;
    }

    private static void add(MessageDigest digest, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        digest.update(ByteBuffer.allocate(4).putInt(bytes.length).array());
        digest.update(bytes);
    }

    private static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
