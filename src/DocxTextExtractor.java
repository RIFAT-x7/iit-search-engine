import edu.du.iit.spl1.bijoy.BijoyConverter;
import edu.du.iit.spl1.bijoy.LegacyEncoding;
import edu.du.iit.spl1.bijoy.SutonnyMjConverter;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
import javax.xml.XMLConstants;
import javax.xml.namespace.QName;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.apache.commons.compress.utils.SeekableInMemoryByteChannel;
import org.apache.poi.openxml4j.exceptions.InvalidFormatException;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.openxml4j.util.ZipArchiveThresholdInputStream;
import org.apache.poi.openxml4j.util.ZipFileZipEntrySource;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.xmlbeans.XmlCursor;
import org.apache.xmlbeans.XmlObject;

final class DocxTextExtractor {
    private static final int MAX_INPUT = 1_048_576;
    private static final int MAX_ENTRIES = 128;
    private static final int MAX_MEMBER = 2_097_152;
    private static final int MAX_INFLATED = 8_388_608;
    private static final int MAX_DEPTH = 64;
    private static final int MAX_ATTRIBUTES = 64;
    private static final int MAX_NAME = 256;
    private static final int MAX_EVENTS = 200_000;
    private static final int MAX_TEXT = 200_000;
    private static final int MAX_TOKENS = 50_000;

    private static final String WORD = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private static final String COMPATIBILITY = "http://schemas.openxmlformats.org/markup-compatibility/2006";
    private static final QName FIELD_MARKER = new QName(WORD, "fldChar");
    private static final QName FIELD_TYPE = new QName(WORD, "fldCharType");
    private static final String TYPES = "http://schemas.openxmlformats.org/package/2006/content-types";
    private static final String RELS = "http://schemas.openxmlformats.org/package/2006/relationships";
    private static final String OFFICE_REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/";
    private static final String WORD_TYPE = "application/vnd.openxmlformats-officedocument.wordprocessingml.";
    private static final String TYPES_FILE = "[Content_Types].xml";
    private static final String ROOT_RELS = "_rels/.rels";
    private static final String MAIN = "word/document.xml";
    private static final String RELS_TYPE = "application/vnd.openxmlformats-package.relationships+xml";
    private static final Pattern SEGMENT = Pattern.compile("(?:[A-Za-z0-9_-][A-Za-z0-9_.-]*|\\.rels)");
    private static final Set<String> ACTIVE_WORD = Set.of(
            "altChunk", "object", "control", "subDoc", "contentPart", "attachedTemplate", "saveThroughXslt", "movie");

    private DocxTextExtractor() { }

    static String extract(byte[] originalBytes) throws DocumentExtractionException {
        return extract(originalBytes, null);
    }

    /** Selects whole eligible groups. Font identification alone never opts a group in. */
    record LegacyConversion(LegacyEncoding variant, BijoyConverter converter, Predicate<String> select) {
        LegacyConversion {
            Objects.requireNonNull(variant);
            Objects.requireNonNull(converter);
            Objects.requireNonNull(select);
        }

        static LegacyConversion bijoy2000(Predicate<String> select) {
            return new LegacyConversion(LegacyEncoding.BIJOY_2000, new SutonnyMjConverter(), select);
        }
    }

    static String extract(byte[] originalBytes, LegacyConversion conversion) throws DocumentExtractionException {
        require(originalBytes != null && originalBytes.length != 0,
                DocumentExtractionException.Reason.INVALID_DOCX);
        require(originalBytes.length <= MAX_INPUT, DocumentExtractionException.Reason.DOCX_INPUT_LIMIT);
        byte[] snapshot = originalBytes.clone();
        try {
            List<Member> members = archiveMembers(snapshot);
            try (var channel = new SeekableInMemoryByteChannel(snapshot);
                 var zip = ZipFile.builder().setSeekableByteChannel(channel).setUseUnicodeExtraFields(false).get()) {
                verifyZipView(zip, members);
                int mainFieldMarkers = validatePackage(inflate(snapshot, members));
                return extractPackage(zip, mainFieldMarkers, conversion);
            }
        } catch (DocumentExtractionException e) {
            // Resource closures can attach library exceptions to the original failure.
            throw failure(e.reason());
        } catch (XMLStreamException | DataFormatException e) {
            throw failure(DocumentExtractionException.Reason.INVALID_DOCX);
        } catch (IOException | RuntimeException e) {
            throw failure(DocumentExtractionException.Reason.DOCX_PARSER_FAILURE);
        }
    }

    private static String extractPackage(ZipFile zip, int mainFieldMarkers, LegacyConversion conversion)
            throws DocumentExtractionException {
        try (var source = new GuardedSource(zip);
             OPCPackage pkg = OPCPackage.open(source);
             XWPFDocument document = new XWPFDocument(pkg)) {
            var body = document.getDocument().getBody();
            var boundaries = mainFieldMarkers == 0 ? null : new FieldBoundaries(body);
            var text = new BodyText(boundaries, conversion == null ? null : new DocxRunFont(document.getStyles()));
            text.blocks(document.getBodyElements());
            invalid(text.fields.isEmpty());
            if (boundaries != null) { boundaries.validate(document.getDocument(), mainFieldMarkers); }
            String result = text.finish(conversion);
            require(result.codePoints().anyMatch(DocxTextExtractor::meaningful),
                    DocumentExtractionException.Reason.DOCX_NO_MEANINGFUL_TEXT);
            require(new TextProcessor().tokenize(result).size() <= MAX_TOKENS,
                    DocumentExtractionException.Reason.DOCX_TOKEN_LIMIT);
            return result;
        } catch (DocumentExtractionException e) {
            throw e;
        } catch (InvalidFormatException | IOException | RuntimeException e) {
            throw failure(DocumentExtractionException.Reason.DOCX_PARSER_FAILURE);
        }
    }

    private static final class GuardedSource extends ZipFileZipEntrySource {
        private final Set<ZipArchiveThresholdInputStream> streams = new HashSet<>();
        private boolean closed;
        private boolean closeFailed;

        GuardedSource(ZipFile zip) { super(zip); }

        @Override
        public InputStream getInputStream(ZipArchiveEntry entry) throws IOException {
            // The source overload is read-only and seekable but does not add this guard.
            InputStream raw = super.getInputStream(entry);
            try {
                var guarded = new ZipArchiveThresholdInputStream(raw) {
                    @Override
                    public void close() throws IOException {
                        if (!streams.contains(this)) { return; }
                        try {
                            super.close();
                            streams.remove(this);
                        } catch (IOException | RuntimeException e) {
                            closeFailed = true;
                            throw e;
                        }
                    }
                };
                streams.add(guarded);
                return guarded;
            } catch (RuntimeException e) {
                raw.close();
                throw e;
            }
        }

        @Override
        public void close() throws IOException {
            if (!closed) {
                closed = true;
                // Cover streams left open by OPC metadata parsers, even on constructor failure.
                for (var stream : List.copyOf(streams)) {
                    try { stream.close(); } catch (IOException | RuntimeException e) { closeFailed = true; }
                }
                try { super.close(); } catch (IOException | RuntimeException e) { closeFailed = true; }
            }
            // POI's read-only revert can swallow close I/O errors. Report them on our close too.
            if (closeFailed) { throw new IOException("DOCX package cleanup failed."); }
        }
    }

    private record Member(String name, int local, int data, int compressed, long size, long crc, int flags, int method) { }

    /** Verify the ZIP envelope and both header views. Commons Compress opens the package view. */
    private static List<Member> archiveMembers(byte[] bytes) throws DocumentExtractionException {
        // OLE/CFB is used for legacy Word and password-encrypted Office packages.
        if (Arrays.equals(bytes, 0, Math.min(8, bytes.length),
                new byte[] {(byte) 0xd0, (byte) 0xcf, 0x11, (byte) 0xe0, (byte) 0xa1, (byte) 0xb1, 0x1a, (byte) 0xe1}, 0, 8)) {
            throw failure(DocumentExtractionException.Reason.UNSUPPORTED_DOCX);
        }
        var zip = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        int end = bytes.length - 22;
        invalid(end >= 0 && zip.getInt(end) == 0x06054b50);
        unsupported(u16(zip, end + 4) == 0 && u16(zip, end + 6) == 0 && u16(zip, end + 20) == 0);
        int count = u16(zip, end + 10);
        require(count <= MAX_ENTRIES, DocumentExtractionException.Reason.DOCX_ARCHIVE_LIMIT);
        long central = u32(zip, end + 16);
        invalid(count > 0 && count == u16(zip, end + 8) && central + u32(zip, end + 12) == end);
        var members = new ArrayList<Member>(count);
        var names = new HashSet<String>();
        int offset = (int) central;
        for (int i = 0; i < count; i++) {
            invalid(offset <= end - 46 && zip.getInt(offset) == 0x02014b50);
            int flags = u16(zip, offset + 8);
            int method = u16(zip, offset + 10);
            // Classic, single-disk, STORED/DEFLATED only. Reject encryption and interpretation-changing flags.
            unsupported((flags & ~(method == 8 ? 0x080e : 0x0800)) == 0 && (method == 0 || method == 8));
            int nameLength = u16(zip, offset + 28);
            int extraLength = u16(zip, offset + 30);
            unsupported(u16(zip, offset + 32) == 0 && u16(zip, offset + 34) == 0);
            invalid(nameLength > 0 && offset + 46 + nameLength + extraLength <= end);
            String name = new String(bytes, offset + 46, nameLength, StandardCharsets.US_ASCII);
            invalid(name.equals(TYPES_FILE) || validPath(name));
            invalid(names.add(name.toLowerCase(Locale.ROOT)));
            validateExtras(zip, offset + 46 + nameLength, extraLength, false);

            long crc = u32(zip, offset + 16);
            long compressed = u32(zip, offset + 20);
            long size = u32(zip, offset + 24);
            long local = u32(zip, offset + 42);
            unsupported(compressed != 0xffffffffL && size != 0xffffffffL && local != 0xffffffffL);
            invalid(local + 30 <= central && compressed <= central);
            int header = (int) local;
            invalid(zip.getInt(header) == 0x04034b50 && u16(zip, header + 6) == flags
                    && u16(zip, header + 4) == u16(zip, offset + 6) && u16(zip, header + 8) == method
                    && zip.getInt(header + 10) == zip.getInt(offset + 12) && u16(zip, header + 26) == nameLength);
            int localExtra = u16(zip, header + 28);
            int data = header + 30 + nameLength + localExtra;
            invalid(data + compressed <= central && Arrays.equals(bytes, header + 30, header + 30 + nameLength,
                    bytes, offset + 46, offset + 46 + nameLength));
            validateExtras(zip, header + 30 + nameLength, localExtra, true);
            boolean descriptor = (flags & 8) != 0;
            invalid(corresponds(zip, header + 14, crc, compressed, size)
                    || descriptor && corresponds(zip, header + 14, 0, 0, 0));
            members.add(new Member(name, header, data, (int) compressed, size, crc, flags, method));
            offset += 46 + nameLength + extraLength;
        }
        invalid(offset == end);
        var physical = members.stream().sorted(Comparator.comparingInt(Member::local)).toList();
        int next = 0;
        for (int i = 0; i < physical.size(); i++) {
            Member member = physical.get(i);
            invalid(member.local == next);
            next = member.data + member.compressed;
            if ((member.flags & 8) != 0) {
                // Accept signed and unsigned classic data descriptors, distinguished by the next record offset.
                int stop = i + 1 == physical.size() ? (int) central : physical.get(i + 1).local;
                if (stop - next == 16 && zip.getInt(next) == 0x08074b50) { next += 4; }
                invalid(stop - next == 12 && corresponds(zip, next, member.crc, member.compressed, member.size));
                next += 12;
            }
        }
        invalid(next == central);
        return members;
    }

    private static void validateExtras(ByteBuffer archive, int start, int length, boolean local)
            throws DocumentExtractionException {
        int end = start + length;
        var seen = new HashSet<Integer>();
        while (start < end) {
            invalid(start <= end - 4);
            int tag = u16(archive, start);
            int size = u16(archive, start + 2);
            invalid(size <= end - start - 4);
            unsupported((tag == 0x5455 || tag == 0x000a || local && tag == 0xa220) && seen.add(tag));
            if (tag == 0xa220) {
                // Support the zero-filled 256- and 512-byte OPC growth hints in the acceptance corpus.
                unsupported((size == 260 || size == 516) && u16(archive, start + 4) == 0xa028
                        && u16(archive, start + 6) == size - 4);
                for (int i = start + 8; i < start + 4 + size; i++) {
                    unsupported(archive.get(i) == 0);
                }
            }
            start += 4 + size;
        }
    }

    private static boolean corresponds(ByteBuffer zip, int offset, long crc, long compressed, long size) {
        return u32(zip, offset) == crc && u32(zip, offset + 4) == compressed && u32(zip, offset + 8) == size;
    }

    private static int u16(ByteBuffer bytes, int offset) { return Short.toUnsignedInt(bytes.getShort(offset)); }
    private static long u32(ByteBuffer bytes, int offset) { return Integer.toUnsignedLong(bytes.getInt(offset)); }

    private static boolean validPath(String name) {
        for (String part : name.split("/", -1)) {
            if (!SEGMENT.matcher(part).matches() || part.endsWith(".")) { return false; }
        }
        return true;
    }

    private static void verifyZipView(ZipFile zip, List<Member> members) throws DocumentExtractionException {
        var entries = zip.getEntries();
        for (Member member : members) {
            invalid(entries.hasMoreElements());
            var entry = entries.nextElement();
            invalid(entry.getName().equals(member.name) && entry.getLocalHeaderOffset() == member.local
                    && entry.getDataOffset() == member.data && entry.getCompressedSize() == member.compressed
                    && entry.getSize() == member.size && entry.getCrc() == member.crc
                    && entry.getMethod() == member.method && entry.getRawFlag() == member.flags);
            unsupported(!entry.isUnixSymlink() && zip.canReadEntryData(entry));
        }
        invalid(!entries.hasMoreElements());
    }

    private static Map<String, byte[]> inflate(byte[] snapshot, List<Member> members)
            throws DataFormatException, DocumentExtractionException {
        var parts = new LinkedHashMap<String, byte[]>();
        int remaining = MAX_INFLATED;
        byte[] buffer = new byte[8192];
        for (Member member : members) {
            int allowance = Math.min(remaining, MAX_MEMBER);
            byte[] data;
            if (member.method == 0) {
                require(member.compressed <= allowance, DocumentExtractionException.Reason.DOCX_ARCHIVE_LIMIT);
                data = Arrays.copyOfRange(snapshot, member.data, member.data + member.compressed);
            } else {
                data = inflateMember(snapshot, member, allowance, buffer);
            }
            var crc = new CRC32();
            crc.update(data);
            invalid(data.length == member.size && crc.getValue() == member.crc);
            parts.put(member.name, data);
            remaining -= data.length;
        }
        return parts;
    }

    private static byte[] inflateMember(byte[] snapshot, Member member, int allowance, byte[] buffer)
            throws DataFormatException, DocumentExtractionException {
        var output = new ByteArrayOutputStream();
        try (var inflater = new Inflater(true)) {
            inflater.setInput(snapshot, member.data, member.compressed);
            while (!inflater.finished()) {
                int room = allowance - output.size();
                int count = inflater.inflate(buffer, 0, Math.min(buffer.length, room + 1));
                require(count <= room, DocumentExtractionException.Reason.DOCX_ARCHIVE_LIMIT);
                invalid(count != 0 || inflater.finished());
                output.write(buffer, 0, count);
            }
            invalid(inflater.getRemaining() == 0);
        }
        return output.toByteArray();
    }

    private record Part(String type, QName root, String relation) { }

    private static Part wordPart(String type, String root, String relation) {
        return new Part(WORD_TYPE + type + "+xml", new QName(WORD, root), OFFICE_REL + relation);
    }

    private static Part part(String name, String type) throws DocumentExtractionException {
        Part allowed = switch (name) {
            case MAIN -> wordPart("document.main", "document", "officeDocument");
            case "word/styles.xml" -> wordPart("styles", "styles", "styles");
            case "word/numbering.xml" -> wordPart("numbering", "numbering", "numbering");
            case "word/settings.xml" -> wordPart("settings", "settings", "settings");
            case "word/webSettings.xml" -> wordPart("webSettings", "webSettings", "webSettings");
            case "word/fontTable.xml" -> wordPart("fontTable", "fonts", "fontTable");
            case "word/comments.xml" -> wordPart("comments", "comments", "comments");
            case "word/footnotes.xml" -> wordPart("footnotes", "footnotes", "footnotes");
            case "word/endnotes.xml" -> wordPart("endnotes", "endnotes", "endnotes");
            case "docProps/core.xml" -> new Part("application/vnd.openxmlformats-package.core-properties+xml",
                    new QName("http://schemas.openxmlformats.org/package/2006/metadata/core-properties", "coreProperties"),
                    RELS + "/metadata/core-properties");
            case "docProps/app.xml" -> new Part("application/vnd.openxmlformats-officedocument.extended-properties+xml",
                    new QName("http://schemas.openxmlformats.org/officeDocument/2006/extended-properties", "Properties"),
                    OFFICE_REL + "extended-properties");
            case "docProps/custom.xml" -> new Part("application/vnd.openxmlformats-officedocument.custom-properties+xml",
                    new QName("http://schemas.openxmlformats.org/officeDocument/2006/custom-properties", "Properties"),
                    OFFICE_REL + "custom-properties");
            default -> otherPart(name, type);
        };
        unsupported(allowed != null && allowed.type.equals(type));
        return allowed;
    }

    private static Part otherPart(String name, String type) {
        if (name.matches("word/header[0-9]+\\.xml")) { return wordPart("header", "hdr", "header"); }
        if (name.matches("word/footer[0-9]+\\.xml")) { return wordPart("footer", "ftr", "footer"); }
        if (name.matches("word/theme/theme[0-9]+\\.xml")) {
            return new Part("application/vnd.openxmlformats-officedocument.theme+xml",
                    new QName("http://schemas.openxmlformats.org/drawingml/2006/main", "theme"), OFFICE_REL + "theme");
        }
        if (name.startsWith("word/media/") && imageType(name).equals(type) && !type.isEmpty()) {
            return new Part(type, null, OFFICE_REL + "image");
        }
        if (name.equals(ROOT_RELS) || name.matches("(?:[A-Za-z0-9_.-]+/)*_rels/[A-Za-z0-9_.-]+\\.rels")) {
            return new Part(RELS_TYPE, new QName(RELS, "Relationships"), "");
        }
        return null;
    }

    private static String imageType(String name) {
        return switch (name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT)) {
            case "png" -> "image/png";
            case "jpeg", "jpg" -> "image/jpeg";
            case "gif" -> "image/gif";
            case "bmp" -> "image/bmp";
            case "tif", "tiff" -> "image/tiff";
            default -> "";
        };
    }

    private static void checkImage(String type, byte[] data) throws DocumentExtractionException {
        // Identify passive raster containers without decoding their payloads.
        unsupported(switch (type) {
            case "image/png" -> starts(data, 137, 80, 78, 71, 13, 10, 26, 10);
            case "image/jpeg" -> starts(data, 255, 216, 255);
            case "image/gif" -> starts(data, 71, 73, 70, 56, 55, 97) || starts(data, 71, 73, 70, 56, 57, 97);
            case "image/bmp" -> starts(data, 66, 77);
            case "image/tiff" -> starts(data, 73, 73, 42, 0) || starts(data, 77, 77, 0, 42);
            default -> false;
        });
    }

    private static boolean starts(byte[] bytes, int... signature) {
        if (bytes.length < signature.length) { return false; }
        for (int i = 0; i < signature.length; i++) {
            if (Byte.toUnsignedInt(bytes[i]) != signature[i]) { return false; }
        }
        return true;
    }

    private static int validatePackage(Map<String, byte[]> bytes)
            throws DocumentExtractionException, XMLStreamException {
        invalid(bytes.keySet().containsAll(Set.of(TYPES_FILE, ROOT_RELS, MAIN)));
        var xml = new XmlPreflight();
        var defaults = new HashMap<String, String>();
        var overrides = new HashMap<String, String>();
        xml.read(bytes.get(TYPES_FILE), new QName(TYPES, "Types"), (r, depth) -> {
            if (depth == 1) { invalid(r.getAttributeCount() == 0); return; }
            invalid(depth == 2 && TYPES.equals(r.getNamespaceURI()) && r.getAttributeCount() == 2);
            String type = attr(r, "ContentType");
            invalid(type.matches("[a-z0-9][a-zA-Z0-9.+-]*/[a-zA-Z0-9.+-]+"));
            String lower = type.toLowerCase(Locale.ROOT);
            unsupported(!lower.contains("macroenabled") && !lower.contains("vba") && !lower.contains("activex")
                    && !lower.contains("oleobject") && !lower.contains("executable") && !lower.contains("encrypted"));
            if (r.getLocalName().equals("Default")) {
                String ext = attr(r, "Extension").toLowerCase(Locale.ROOT);
                invalid(ext.matches("[a-z0-9]+") && defaults.putIfAbsent(ext, type) == null);
            } else {
                invalid(r.getLocalName().equals("Override"));
                String name = attr(r, "PartName");
                invalid(name.startsWith("/") && !name.substring(1).equals(TYPES_FILE)
                        && bytes.containsKey(name.substring(1)) && overrides.putIfAbsent(name.substring(1), type) == null);
            }
        });
        var parts = new LinkedHashMap<String, Part>();
        for (String name : bytes.keySet()) {
            if (name.equals(TYPES_FILE)) { continue; }
            String ext = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
            String type = overrides.getOrDefault(name, defaults.get(ext));
            invalid(type != null);
            parts.put(name, part(name, type));
        }
        var graph = new HashMap<String, Set<String>>();
        int[] mainFieldMarkers = {0};
        for (var entry : parts.entrySet()) {
            String name = entry.getKey();
            Part part = entry.getValue();
            byte[] data = bytes.get(name);
            if (part.root == null) {
                checkImage(part.type, data);
            } else if (part.type.equals(RELS_TYPE)) {
                readRelationships(xml, name, data, parts, graph);
            } else {
                int[] bodies = {0};
                boolean main = name.equals(MAIN);
                xml.read(data, part.root, (r, depth) -> {
                    if (main) {
                        if (depth == 2 && r.getName().equals(new QName(WORD, "body"))) { bodies[0]++; }
                        if (FIELD_MARKER.equals(r.getName())) { mainFieldMarkers[0]++; }
                    }
                });
                if (main) { invalid(bodies[0] == 1); }
            }
        }
        var visited = new HashSet<String>();
        for (String name : graph.keySet()) { rejectCycles(name, graph, new HashSet<>(), visited); }
        return mainFieldMarkers[0];
    }

    private static void readRelationships(XmlPreflight xml, String name, byte[] data, Map<String, Part> parts,
                                          Map<String, Set<String>> graph)
            throws XMLStreamException, DocumentExtractionException {
        boolean root = name.equals(ROOT_RELS);
        int relSegment = root ? 0 : name.lastIndexOf("_rels/");
        String directory = name.substring(0, relSegment);
        String owner = root ? "" : directory + name.substring(relSegment + 6, name.length() - 5);
        invalid(root || parts.containsKey(owner) && parts.get(owner).root != null && !parts.get(owner).type.equals(RELS_TYPE));
        var ids = new HashSet<String>();
        var targets = new HashSet<String>();
        graph.put(owner, targets);
        int[] mainLinks = {0};
        xml.read(data, new QName(RELS, "Relationships"), (r, depth) -> {
            if (depth == 1) { invalid(r.getAttributeCount() == 0); return; }
            invalid(depth == 2 && r.getName().equals(new QName(RELS, "Relationship")));
            String id = attr(r, "Id");
            invalid(id.matches("[A-Za-z_][A-Za-z0-9_.-]*") && ids.add(id));
            String type = attr(r, "Type");
            String target = attr(r, "Target");
            String mode = r.getAttributeValue(XMLConstants.NULL_NS_URI, "TargetMode");
            invalid(r.getAttributeCount() == (mode == null ? 3 : 4));
            if ("External".equals(mode)) {
                unsupported(!root && (type.equals(OFFICE_REL + "hyperlink") || type.equals(OFFICE_REL + "image")));
                URI uri;
                try { uri = URI.create(target); } catch (IllegalArgumentException e) {
                    throw failure(DocumentExtractionException.Reason.INVALID_DOCX);
                }
                String scheme = uri.getScheme();
                unsupported("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)
                        || type.equals(OFFICE_REL + "hyperlink") && "mailto".equalsIgnoreCase(scheme));
                return;
            }
            invalid(mode == null || mode.equals("Internal"));
            String path = target.startsWith("/") ? target.substring(1) : directory + target;
            invalid(validPath(path) && parts.containsKey(path));
            Part destination = parts.get(path);
            unsupported(type.equals(destination.relation) && !type.isEmpty());
            unsupported(root == (path.equals(MAIN) || path.startsWith("docProps/")));
            if (path.equals(MAIN)) { mainLinks[0]++; }
            targets.add(path);
        });
        if (root) { invalid(mainLinks[0] == 1); }
    }

    private static void rejectCycles(String name, Map<String, Set<String>> graph, Set<String> active,
                                     Set<String> visited) throws DocumentExtractionException {
        invalid(!active.contains(name));
        if (!visited.add(name)) { return; }
        active.add(name);
        for (String target : graph.getOrDefault(name, Set.of())) { rejectCycles(target, graph, active, visited); }
        active.remove(name);
    }

    private static String attr(XMLStreamReader r, String name) throws DocumentExtractionException {
        String value = r.getAttributeValue(XMLConstants.NULL_NS_URI, name);
        invalid(value != null && !value.isEmpty());
        return value;
    }

    @FunctionalInterface
    private interface StartElement {
        void accept(XMLStreamReader reader, int depth) throws DocumentExtractionException;
    }

    private static final class XmlPreflight {
        private final XMLInputFactory factory = XMLInputFactory.newDefaultFactory();
        private int events;

        XmlPreflight() {
            factory.setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, true);
            factory.setProperty(XMLInputFactory.IS_VALIDATING, false);
            factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
            factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
            factory.setProperty(XMLInputFactory.IS_REPLACING_ENTITY_REFERENCES, true);
            factory.setProperty(XMLInputFactory.IS_COALESCING, false);
            factory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            // Provider backstops sit above the exact application limits and use this factory only.
            factory.setProperty("jdk.xml.maxElementDepth", MAX_DEPTH + 1);
            factory.setProperty("jdk.xml.elementAttributeLimit", 2 * MAX_ATTRIBUTES);
            factory.setProperty("jdk.xml.maxXMLNameLimit", 1024);
            factory.setXMLResolver((publicId, systemId, base, namespace) -> { throw new XMLStreamException(); });
        }

        void read(byte[] bytes, QName root, StartElement onStart) throws XMLStreamException, DocumentExtractionException {
            XMLStreamReader reader = factory.createXMLStreamReader(new ByteArrayInputStream(bytes));
            try {
                int depth = 0;
                boolean rootSeen = false;
                while (true) {
                    // Count each cursor event once, including document start/end and comments.
                    limit(++events <= MAX_EVENTS);
                    switch (reader.getEventType()) {
                        case XMLStreamConstants.START_ELEMENT -> {
                            limit(++depth <= MAX_DEPTH);
                            limit(reader.getAttributeCount() + reader.getNamespaceCount() <= MAX_ATTRIBUTES);
                            checkName(reader.getName());
                            for (int i = 0; i < reader.getAttributeCount(); i++) {
                                QName name = reader.getAttributeName(i);
                                checkName(name);
                                unsupported(!(XMLConstants.W3C_XML_SCHEMA_INSTANCE_NS_URI.equals(name.getNamespaceURI())
                                        && Set.of("schemaLocation", "noNamespaceSchemaLocation").contains(name.getLocalPart())));
                            }
                            for (int i = 0; i < reader.getNamespaceCount(); i++) {
                                String prefix = reader.getNamespacePrefix(i);
                                limit(prefix == null || 6 + prefix.length() <= MAX_NAME); // xmlns:prefix
                            }
                            if (depth == 1) {
                                unsupported(reader.getName().equals(root));
                                rootSeen = true;
                            }
                            String ns = reader.getNamespaceURI();
                            unsupported(!"http://www.w3.org/2001/XInclude".equals(ns)
                                    && !(WORD.equals(ns) && ACTIVE_WORD.contains(reader.getLocalName())));
                            onStart.accept(reader, depth);
                        }
                        case XMLStreamConstants.END_ELEMENT -> depth--;
                        case XMLStreamConstants.DTD, XMLStreamConstants.ENTITY_REFERENCE,
                             XMLStreamConstants.PROCESSING_INSTRUCTION ->
                            throw failure(DocumentExtractionException.Reason.UNSUPPORTED_DOCX);
                        case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> {
                            if (root.getNamespaceURI().equals(TYPES) || root.getNamespaceURI().equals(RELS)) {
                                invalid(reader.isWhiteSpace());
                            }
                        }
                        default -> { }
                    }
                    if (!reader.hasNext()) { break; }
                    reader.next();
                }
                invalid(rootSeen && depth == 0);
            } finally {
                reader.close();
            }
        }

        private static void checkName(QName name) throws DocumentExtractionException {
            int prefix = name.getPrefix().length();
            limit(name.getLocalPart().length() + (prefix == 0 ? 0 : prefix + 1) <= MAX_NAME);
        }

        private static void limit(boolean condition) throws DocumentExtractionException {
            require(condition, DocumentExtractionException.Reason.DOCX_XML_LIMIT);
        }
    }

    private static final class FieldState {
        private final ArrayDeque<Boolean> fields = new ArrayDeque<>();

        boolean isEmpty() { return fields.isEmpty(); }

        void accept(String type) throws DocumentExtractionException {
            invalid(type != null);
            switch (type) {
                case "begin" -> fields.push(false);
                case "separate" -> {
                    invalid(!fields.isEmpty() && !fields.pop());
                    fields.push(true);
                }
                case "end" -> {
                    invalid(!fields.isEmpty());
                    fields.pop();
                }
                default -> throw failure(DocumentExtractionException.Reason.INVALID_DOCX);
            }
        }
    }

    private static final class FieldBoundaries {
        private static final Region SUPPORTED = new Region(null, false, false);
        private final Set<XmlObject> supported = Collections.newSetFromMap(new IdentityHashMap<>());

        FieldBoundaries(XmlObject body) throws DocumentExtractionException {
            invalid(body != null);
            include(body);
        }

        void include(XmlObject node) {
            try (var path = node.newCursor()) {
                // XWPF may expose a table row through intervening wrappers. Keep their actual
                // ancestry, stopping at the first path we have already recorded.
                while (path.isStart() && supported.add(path.getObject()) && path.toParent()) { }
            }
        }

        void validate(XmlObject document, int expectedMarkers) throws DocumentExtractionException {
            var ancestry = new ArrayDeque<Region>();
            int markers = 0;
            try (var node = document.newCursor()) {
                invalid(isWord(node, "document"));
                do {
                    if (node.isStart()) {
                        Region region = region(node, ancestry.peek());
                        ancestry.push(region);
                        if (FIELD_MARKER.equals(node.getName())) {
                            markers++;
                            if (region.fields != null) {
                                region.fields.accept(node.getAttributeText(FIELD_TYPE));
                            }
                        }
                    } else if (node.isEnd()) {
                        Region finished = ancestry.pop();
                        if (finished.boundary) { invalid(finished.fields.isEmpty()); }
                        if (ancestry.isEmpty()) { break; }
                    }
                } while (!node.toNextToken().isNone());
            }
            // Fail closed if the exact source and the materialized story disagree on markers.
            invalid(ancestry.isEmpty() && markers == expectedMarkers);
        }

        private Region region(XmlCursor node, Region parent) throws DocumentExtractionException {
            QName name = node.getName();
            boolean compatibility = COMPATIBILITY.equals(name.getNamespaceURI());
            boolean alternatives = compatibility && "AlternateContent".equals(name.getLocalPart());
            boolean branch = compatibility && ("Choice".equals(name.getLocalPart()) || "Fallback".equals(name.getLocalPart()));
            boolean separateStory = alternatives || branch || isWord(node, "txbxContent") || isWord(node, "fldSimple");
            if ((parent == null || parent.fields == null) && supported.contains(node.getObject())) {
                invalid(!separateStory);
                return SUPPORTED;
            }
            if (parent == null || parent.fields == null || parent.alternatives || separateStory) {
                return new Region(new FieldState(), true, alternatives);
            }
            return new Region(parent.fields, false, false);
        }

        private record Region(FieldState fields, boolean boundary, boolean alternatives) { }
    }

    private static final class BodyText {
        private final CanonicalText output = new CanonicalText();
        private final FieldState fields = new FieldState();
        private final char[] textChunk = new char[1024];
        private final FieldBoundaries boundaries;
        private final DocxRunFont fonts;
        private final List<Fragment> fragments;
        private final StringBuilder group = new StringBuilder();
        private DocxRunFont.Font groupFont;

        private record Fragment(String text, boolean candidate, boolean separator) { }

        BodyText(FieldBoundaries boundaries, DocxRunFont fonts) {
            this.boundaries = boundaries;
            this.fonts = fonts;
            fragments = fonts == null ? null : new ArrayList<>();
        }

        private void endGroup() {
            if (group.isEmpty()) { return; }
            fragments.add(new Fragment(group.toString(), true, false));
            group.setLength(0);
            groupFont = null;
        }

        private void separator(char value) throws DocumentExtractionException {
            endGroup();
            output.separator(value);
            if (fragments != null) { fragments.add(new Fragment(String.valueOf(value), false, true)); }
        }

        String finish(LegacyConversion conversion) throws DocumentExtractionException {
            String original = output.finish();
            if (conversion == null) { return original; }
            endGroup();
            var converted = new CanonicalText();
            for (Fragment fragment : fragments) {
                if (fragment.separator()) {
                    converted.separator(fragment.text().charAt(0));
                } else {
                    String text = fragment.text();
                    if (fragment.candidate()) { text = convertSelected(conversion, text); }
                    converted.write(text);
                }
            }
            return converted.finish();
        }

        private static String convertSelected(LegacyConversion conversion, String text)
                throws DocumentExtractionException {
            var reason = DocumentExtractionException.Reason.DOCX_CONVERSION_FAILURE;
            try {
                if (!conversion.select().test(text)) { return text; }
                var result = conversion.converter().convert(text, 0, text.length(), conversion.variant());
                require(result != null && result.issues().isEmpty() && !result.mappingVersion().isBlank(), reason);
                require(result.text().codePoints().noneMatch(cp -> cp == 0 || cp >= 0xd800 && cp <= 0xdfff), reason);
                return result.text();
            } catch (RuntimeException failure) {
                throw failure(reason);
            }
        }

        private void include(XmlObject node) {
            if (boundaries != null) { boundaries.include(node); }
        }

        void blocks(List<IBodyElement> blocks) throws DocumentExtractionException {
            blocks(blocks, false);
        }

        private void blocks(List<IBodyElement> blocks, boolean tableStyleUncertain) throws DocumentExtractionException {
            boolean first = true;
            for (IBodyElement block : blocks) {
                if (!(block instanceof XWPFParagraph) && !(block instanceof XWPFTable)) { continue; }
                if (!first) { separator('\n'); }
                first = false;
                if (block instanceof XWPFParagraph paragraph) { paragraph(paragraph, tableStyleUncertain); }
                else { table((XWPFTable) block, tableStyleUncertain); }
            }
        }

        private void table(XWPFTable table, boolean outerStyleUncertain) throws DocumentExtractionException {
            include(table.getCTTbl());
            boolean uncertain = outerStyleUncertain || fonts != null && fonts.tableStyleUncertain(table.getCTTbl());
            boolean firstRow = true;
            for (var row : table.getRows()) {
                include(row.getCtRow());
                if (!firstRow) { separator('\n'); }
                firstRow = false;
                boolean firstCell = true;
                for (var cell : row.getTableCells()) {
                    include(cell.getCTTc());
                    if (!firstCell) { separator('\t'); }
                    firstCell = false;
                    blocks(cell.getBodyElements(), uncertain);
                }
            }
        }

        private void paragraph(XWPFParagraph paragraph, boolean tableStyleUncertain) throws DocumentExtractionException {
            include(paragraph.getCTP());
            // XWPF's flattened run list includes fields and revisions. Visit only direct runs
            // and runs directly inside a hyperlink in the paragraph's XMLBeans node.
            try (var cursor = paragraph.getCTP().newCursor()) {
                if (!cursor.toFirstChild()) { return; }
                do {
                    if (isWord(cursor, "r")) {
                        run(cursor, paragraph.getCTP(), tableStyleUncertain);
                    } else if (isWord(cursor, "hyperlink")) {
                        endGroup();
                        if (boundaries != null) { include(cursor.getObject()); }
                        try (var link = cursor.newCursor()) {
                            if (link.toFirstChild()) {
                                do {
                                    if (isWord(link, "r")) { run(link, paragraph.getCTP(), tableStyleUncertain); }
                                    else { endGroup(); }
                                } while (link.toNextSibling());
                            }
                        }
                        endGroup();
                    } else { endGroup(); }
                } while (cursor.toNextSibling());
            }
            endGroup();
        }

        private void run(XmlCursor position, XmlObject paragraph, boolean tableStyleUncertain)
                throws DocumentExtractionException {
            if (boundaries != null) { include(position.getObject()); }
            try (var cursor = position.newCursor()) {
                boolean hidden = hidden(cursor);
                var font = fonts == null || hidden
                        ? null : fonts.resolve(paragraph, position, tableStyleUncertain);
                if (!Objects.equals(groupFont, font)) { endGroup(); }
                if (!cursor.toFirstChild()) { endGroup(); return; }
                do {
                    if (FIELD_MARKER.equals(cursor.getName())) {
                        endGroup();
                        if (boundaries != null) { include(cursor.getObject()); }
                        fields.accept(cursor.getAttributeText(FIELD_TYPE));
                    } else if (!hidden && fields.isEmpty()) {
                        if (isWord(cursor, "t")) {
                            textLeaf(cursor, font);
                        } else if (isWord(cursor, "tab")) {
                            separator('\t');
                        } else if (isWord(cursor, "br") || isWord(cursor, "cr")) {
                            separator('\n');
                        } else if (!isWord(cursor, "rPr")) { endGroup(); }
                    } else { endGroup(); }
                } while (cursor.toNextSibling());
            }
        }

        private void textLeaf(XmlCursor position, DocxRunFont.Font font) throws DocumentExtractionException {
            try (var leaf = position.newCursor()) {
                if (leaf.toFirstChild()) { endGroup(); return; } // Do not read unsupported descendants.
                var accepted = fragments == null ? null : new StringBuilder();
                leaf.toNextToken();
                while (!leaf.isEnd()) {
                    if (leaf.isText()) {
                        int count = leaf.getChars(textChunk, 0, textChunk.length);
                        invalid(count > 0 && leaf.toNextChar(count) == count);
                        for (int i = 0; i < count; i++) { output.write(textChunk[i]); }
                        if (accepted != null) { accepted.append(textChunk, 0, count); }
                    } else {
                        invalid(!leaf.toNextToken().isNone());
                    }
                }
                if (accepted == null || accepted.isEmpty()) { return; }
                String text = accepted.toString();
                if (font != null && font.legacyCandidate(text)) {
                    groupFont = font;
                    group.append(text);
                } else {
                    endGroup();
                    fragments.add(new Fragment(text, false, false));
                }
            }
        }

        private boolean hidden(XmlCursor position) throws DocumentExtractionException {
            boolean hidden = false;
            try (var cursor = position.newCursor()) {
                var properties = new QName(WORD, "rPr");
                if (!cursor.toChild(properties)) { return false; }
                try (var sibling = cursor.newCursor()) {
                    invalid(!sibling.toNextSibling(properties));
                }
                if (cursor.toFirstChild()) {
                    do {
                        if (isWord(cursor, "vanish") || isWord(cursor, "specVanish") || isWord(cursor, "webHidden")) {
                            String value = cursor.getAttributeText(new QName(WORD, "val"));
                            if (value == null || Set.of("1", "true", "on").contains(value)) { hidden = true; }
                            else { invalid(Set.of("0", "false", "off").contains(value)); }
                        }
                    } while (cursor.toNextSibling());
                }
                return hidden;
            }
        }

    }

    private static boolean isWord(XmlCursor cursor, String local) {
        return new QName(WORD, local).equals(cursor.getName());
    }

    // Package-private only so tests can exercise UTF-16 sequences XML itself rejects.
    static final class CanonicalText {
        private final StringBuilder value = new StringBuilder();
        private boolean cr;
        private char high;

        void write(String fragment) throws DocumentExtractionException {
            for (int i = 0; i < fragment.length(); i++) {
                write(fragment.charAt(i));
            }
        }

        private void write(char ch) throws DocumentExtractionException {
            if (high != 0) {
                invalid(Character.isLowSurrogate(ch));
                append(high);
                append(ch);
                high = 0;
                return;
            }
            if (cr) {
                cr = false;
                append('\n');
                if (ch == '\n') { return; }
            }
            invalid(ch != 0 && !Character.isLowSurrogate(ch));
            if (Character.isHighSurrogate(ch)) { high = ch; }
            else if (ch == '\r') { cr = true; }
            else if (ch == '\u0085' || ch == '\u2028' || ch == '\u2029') { append('\n'); }
            else if (ch != '\ufeff' || !value.isEmpty()) {
                append(ch != '\t' && ch != '\n' && Character.isISOControl(ch) ? ' ' : ch);
            }
        }

        void separator(char separator) throws DocumentExtractionException {
            flush();
            append(separator);
        }

        String finish() throws DocumentExtractionException {
            flush();
            return value.toString();
        }

        private void flush() throws DocumentExtractionException {
            invalid(high == 0);
            if (cr) {
                cr = false;
                append('\n');
            }
        }

        private void append(char ch) throws DocumentExtractionException {
            require(value.length() < MAX_TEXT, DocumentExtractionException.Reason.DOCX_TEXT_LIMIT);
            value.append(ch);
        }
    }

    private static boolean meaningful(int cp) {
        if (cp == 0xfffd) { return false; }
        if (Character.isLetterOrDigit(cp)) { return true; }
        return switch (Character.getType(cp)) {
            case Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION,
                 Character.END_PUNCTUATION, Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION,
                 Character.OTHER_PUNCTUATION, Character.MATH_SYMBOL, Character.CURRENCY_SYMBOL,
                 Character.MODIFIER_SYMBOL, Character.OTHER_SYMBOL -> true;
            default -> false;
        };
    }

    private static void invalid(boolean condition) throws DocumentExtractionException {
        require(condition, DocumentExtractionException.Reason.INVALID_DOCX);
    }

    private static void unsupported(boolean condition) throws DocumentExtractionException {
        require(condition, DocumentExtractionException.Reason.UNSUPPORTED_DOCX);
    }

    private static void require(boolean condition, DocumentExtractionException.Reason reason)
            throws DocumentExtractionException {
        if (!condition) { throw failure(reason); }
    }

    private static DocumentExtractionException failure(DocumentExtractionException.Reason reason) {
        return new DocumentExtractionException(reason);
    }
}
