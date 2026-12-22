import edu.du.iit.spl1.bijoy.BijoyConverter;
import edu.du.iit.spl1.bijoy.ConversionResult;
import edu.du.iit.spl1.bijoy.LegacyEncoding;
import edu.du.iit.spl1.bijoy.VersionedLegacyMapping;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;
import javax.xml.stream.XMLInputFactory;
import org.apache.poi.poifs.crypt.EncryptionInfo;
import org.apache.poi.poifs.crypt.EncryptionMode;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.xwpf.usermodel.XWPFDocument;

final class DocxTextExtractorTests {
    private static final String W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private static final String R = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/";
    private static final String P = "http://schemas.openxmlformats.org/package/2006/relationships";
    private static final String TYPES = "http://schemas.openxmlformats.org/package/2006/content-types";
    private static final String MAIN_TYPE = "application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml";
    private static final String WORD_TYPE = "application/vnd.openxmlformats-officedocument.wordprocessingml.";
    private static final String CT = "[Content_Types].xml";
    private static final String ROOT = "_rels/.rels";
    private static final String MAIN = "word/document.xml";
    private static final String DOC_RELS = "word/_rels/document.xml.rels";

    @FunctionalInterface
    private interface Check { void run() throws Exception; }

    private static int passed;
    private static int failed;

    public static void main(String[] args) throws Exception {
        if (args.length == 2 && args[0].equals("--measure")) {
            measure(args[1]);
            return;
        }

        run("Minimal independent Transitional document", () -> equal("Notice", read(p("Notice"))));
        run("POI-generated document uses the same profile", () -> equal("IIT Notice\nSecond line", extract(poiDocument())));
        run("Split runs, paragraphs and meaningful edge whitespace", () -> {
            equal(" IIT Notice \nCoursework ",
                    read("<w:p>" + t(" IIT ") + t("Not") + t("ice ") + "</w:p>" + p("Coursework ")));
        });
        run("Explicit tabs and breaks remain in run order", () -> {
            equal("one\ttwo\nthree\nfour", read("<w:p><w:r><w:t>one</w:t><w:tab/><w:t>two</w:t>"
                    + "<w:br/><w:t>three</w:t><w:cr/><w:t>four</w:t></w:r></w:p>"));
        });
        run("External hyperlink labels are emitted without following targets", () -> {
            var f = fixture("<w:p>" + t("See ") + "<w:hyperlink r:id=\"link\">" + t("Notice")
                    + "</w:hyperlink>" + t(" today") + "</w:p>");
            f.relations(rel("link", R + "hyperlink", "https://example.invalid/iit", "External"));
            equal("See Notice today", extract(zip(f.parts)));
        });
        run("External image relationship remains inert", () -> {
            var f = fixture(p("Image label")
                    + "<w:p><w:r><w:drawing><a:blip xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\""
                    + " r:link=\"picture\"/></w:drawing></w:r></w:p>");
            f.relations(rel("picture", R + "image", "https://example.invalid/image.png", "External"));
            equal("Image label\n", extract(zip(f.parts)));
        });
        run("Mixed blocks and multi-row table order", () -> {
            equal("Notice\nCourse\tRoom\nAlgorithms\t301\nEnd",
                    read(p("Notice") + table(row(cell(p("Course")), cell(p("Room"))),
                            row(cell(p("Algorithms")), cell(p("301")))) + p("End")));
        });
        run("Empty structural items and trailing cells keep separators", () -> {
            equal("\nStart\n\ta\t\n\n", read(p("") + p("Start")
                    + table(row(cell(p("")), cell(p("a")), cell(""))) + table("") + p("")));
            equal("a\n", read(p("a") + table(row())));
        });
        run("Nested table and sibling cell blocks preserve document order", () -> {
            equal("before\none\ttwo\nafter\tright", read(table(row(
                    cell(p("before") + table(row(cell(p("one")), cell(p("two")))) + p("after")),
                    cell(p("right"))))));
        });
        run("Unicode and supplementary characters survive", () -> equal("IIT বাংলা 😀 𐐀", read(p("IIT বাংলা 😀 𐐀"))));
        run("Meaningful Bangla is preserved and yields Unicode tokens", () -> {
            String text = read(p("বাংলা একাডেমিক নোটিশ"));
            equal("বাংলা একাডেমিক নোটিশ", text);
            equal(List.of("বাংলা", "একাডেমিক", "নোটিশ"), new TextProcessor().tokenize(text));
        });
        run("Stop words and adjacent positions survive block separators", () -> {
            equal(List.of("study", "in", "the", "hall", "today"), new TextProcessor().tokenize(
                    read(p("Study in") + table(row(cell(p("the")), cell(p("hall")))) + p("today"))));
        });
        run("Repeat extraction is deterministic and preserves caller bytes", () -> {
            byte[] docx = zip(fixture(p("Independent notice")).parts);
            byte[] saved = docx.clone();
            equal(extract(docx), extract(docx));
            check(Arrays.equals(saved, docx), "Caller byte array changed");
        });

        run("Headers and footers are parsed but excluded", () -> {
            var f = fixture(p("Body only") + "<w:sectPr><w:headerReference w:type=\"default\" r:id=\"h\"/>"
                    + "<w:footerReference w:type=\"default\" r:id=\"f\"/></w:sectPr>");
            f.wordPart("word/header1.xml", "header", word("hdr", p("HEADER_MARKER")));
            f.wordPart("word/footer1.xml", "footer", word("ftr", p("FOOTER_MARKER")));
            f.relations(rel("h", R + "header", "header1.xml", null) + rel("f", R + "footer", "footer1.xml", null));
            equal("Body only", extract(zip(f.parts)));
        });
        run("Comments, footnotes and endnotes are excluded", () -> {
            var f = fixture("<w:p>" + t("Body") + "<w:commentRangeStart w:id=\"1\"/>" + t(" only")
                    + "<w:commentRangeEnd w:id=\"1\"/><w:r><w:commentReference w:id=\"1\"/>"
                    + "<w:footnoteReference w:id=\"2\"/><w:endnoteReference w:id=\"3\"/></w:r></w:p>");
            f.wordPart("word/comments.xml", "comments", word("comments",
                    "<w:comment w:id=\"1\" w:author=\"Fictional\">" + p("COMMENT_MARKER") + "</w:comment>"));
            f.wordPart("word/footnotes.xml", "footnotes", word("footnotes",
                    "<w:footnote w:id=\"2\">" + p("FOOTNOTE_MARKER") + "</w:footnote>"));
            f.wordPart("word/endnotes.xml", "endnotes", word("endnotes",
                    "<w:endnote w:id=\"3\">" + p("ENDNOTE_MARKER") + "</w:endnote>"));
            f.relations(rel("comments", R + "comments", "comments.xml", null)
                    + rel("foot", R + "footnotes", "footnotes.xml", null)
                    + rel("end", R + "endnotes", "endnotes.xml", null));
            equal("Body only", extract(zip(f.parts)));
        });
        run("Drawing text, text boxes and ordinary raster pictures are ignored", () -> {
            var f = fixture("<w:p>" + t("Body") + "<w:r><w:drawing><x:wrap xmlns:x=\"urn:fictional\">"
                    + "<x:t>DRAWING_MARKER</x:t></x:wrap></w:drawing><w:pict>"
                    + "<v:shape xmlns:v=\"urn:schemas-microsoft-com:vml\"><v:textbox><w:txbxContent>"
                    + p("BOX_MARKER") + "</w:txbxContent></v:textbox></v:shape></w:pict></w:r></w:p>");
            f.parts.put("word/media/image1.png", png());
            f.relations(rel("image", R + "image", "media/image1.png", null));
            equal("Body", extract(zip(f.parts)));
        });
        run("Revision, unknown, compatibility and simple-field subtrees are excluded", () -> {
            equal("Only visible", read("<w:p>" + t("Only ")
                    + "<w:ins w:id=\"1\">" + t("INSERT_MARKER") + "</w:ins>"
                    + "<w:del w:id=\"2\"><w:r><w:delText>DELETE_MARKER</w:delText></w:r></w:del>"
                    + "<w:fldSimple w:instr=\"DATE\">" + t("SIMPLE_FIELD_MARKER") + "</w:fldSimple>"
                    + "<x:unknown xmlns:x=\"urn:example\">" + t("UNKNOWN_MARKER") + "</x:unknown>"
                    + "<mc:AlternateContent xmlns:mc=\"http://schemas.openxmlformats.org/markup-compatibility/2006\">"
                    + "<mc:Fallback>" + t("ALTERNATE_MARKER") + "</mc:Fallback></mc:AlternateContent>"
                    + t("visible") + "</w:p>"));
        });
        run("Direct run hiding and inherited-style limitation", () -> {
            var f = fixture("<w:p><w:r><w:rPr><w:vanish/></w:rPr><w:t>HIDDEN_MARKER</w:t></w:r>"
                    + "<w:r><w:rPr><w:webHidden w:val=\"on\"/></w:rPr><w:t>WEB_MARKER</w:t></w:r>"
                    + "<w:r><w:rPr><w:vanish w:val=\"0\"/></w:rPr><w:t>Visible </w:t></w:r>"
                    + "<w:r><w:rPr><w:rStyle w:val=\"HiddenStyle\"/></w:rPr><w:t>Inherited</w:t></w:r></w:p>");
            f.wordPart("word/styles.xml", "styles", word("styles", "<w:style w:type=\"character\" w:styleId=\"HiddenStyle\">"
                    + "<w:name w:val=\"Hidden Style\"/><w:rPr><w:vanish/></w:rPr></w:style>"));
            f.relations(rel("style", R + "styles", "styles.xml", null));
            equal("Visible Inherited", extract(zip(f.parts)));
            expect(DocumentExtractionException.Reason.INVALID_DOCX, zip(fixture(
                    "<w:p><w:r><w:rPr/><w:rPr><w:vanish/></w:rPr><w:t>AMBIGUOUS_MARKER</w:t></w:r></w:p>").parts));
        });
        run("Complex field markers in one run suppress instructions and results", () -> {
            equal("before after", read("<w:p><w:r><w:t>before </w:t>" + fieldMarker("begin")
                    + "<w:instrText>INSTR_MARKER</w:instrText>" + fieldMarker("separate")
                    + "<w:t>RESULT_MARKER</w:t>" + fieldMarker("end") + "<w:t>after</w:t></w:r></w:p>"));
        });
        run("Nested complex fields remain suppressed across paragraphs", () -> {
            equal("Before\nAfter", read("<w:p>" + t("Before") + field("begin") + field("separate") + t("OUTER_MARKER")
                    + "</w:p><w:p>" + field("begin") + field("separate") + t("INNER_MARKER") + field("end")
                    + t("STILL_OUTER") + field("end") + t("After") + "</w:p>"));
        });
        run("Unbalanced and malformed fields fail after readable content", () -> {
            for (String markers : List.of(field("begin"), field("separate"), field("end"),
                    field("begin") + field("separate") + field("separate"), field("bad"))) {
                expect(DocumentExtractionException.Reason.INVALID_DOCX, zip(fixture(p("Readable")
                        + "<w:p>" + markers + t("PRIVATE_FIELD_MARKER") + "</w:p>").parts));
            }
        });

        run("Hidden begin still opens the supported field", () ->
                equal("Before After", read("<w:p>" + t("Before ") + hiddenField("begin") + field("separate")
                        + t("HIDDEN_BEGIN_CACHE") + field("end") + t("After") + "</w:p>")));
        run("Hidden separator still switches the supported field", () ->
                equal("Before After", read("<w:p>" + t("Before ") + field("begin") + hiddenField("separate")
                        + t("HIDDEN_SEPARATOR_CACHE") + field("end") + t("After") + "</w:p>")));
        run("Hidden end still closes the supported field", () ->
                equal("Before After", read("<w:p>" + t("Before ") + field("begin") + field("separate")
                        + t("HIDDEN_END_CACHE") + hiddenField("end") + t("After") + "</w:p>")));
        run("Nested complex fields span hidden and visible runs", () ->
                equal("Before After", read("<w:p>" + t("Before ") + hiddenField("begin") + field("separate")
                        + t("HIDDEN_NESTED_OUTER") + field("begin") + hiddenField("separate")
                        + t("HIDDEN_NESTED_INNER") + hiddenField("end") + t("HIDDEN_STILL_OUTER")
                        + field("end") + t("After") + "</w:p>")));
        run("Hidden field transitions span paragraphs", () ->
                equal("Before\nAfter", read("<w:p>" + t("Before") + hiddenField("begin") + "</w:p><w:p>"
                        + hiddenField("separate") + t("PARAGRAPH_CACHE") + hiddenField("end") + t("After") + "</w:p>")));
        run("A complete field inside one excluded revision is omitted", () ->
                equal("Before After", read("<w:p>" + t("Before ") + revision("ins", 1,
                        completeField("COMPLETE_REVISION_CACHE")) + t("After") + "</w:p>")));
        run("Excluded begin with visible separator and end is rejected", () ->
                invalidField("<w:p>" + t("Before ") + revision("ins", 1, field("begin"))
                        + field("separate") + t("EXCLUDED_BEGIN_CACHE") + field("end") + t("After") + "</w:p>"));
        run("Visible begin with excluded end is rejected", () ->
                invalidField("<w:p>" + t("Before ") + field("begin") + field("separate")
                        + t("EXCLUDED_END_CACHE") + revision("ins", 1, field("end")) + t("After") + "</w:p>"));
        run("Field boundaries in two excluded revisions cannot enclose visible text", () ->
                invalidField("<w:p>" + t("Before ") + revision("ins", 1, field("begin") + field("separate"))
                        + t("REVISION_SPLIT_CACHE") + revision("ins", 2, field("end")) + t(" After") + "</w:p>"));
        run("Field boundaries in two compatibility blocks cannot enclose visible text", () ->
                invalidField("<w:p>" + t("Before ") + alternate(fallback(field("begin") + field("separate")))
                        + t("COMPAT_SPLIT_CACHE") + alternate(fallback(field("end"))) + t(" After") + "</w:p>"));

        run("Fields cannot cross skipped body-level controls", () -> {
            String start = "<w:sdt><w:sdtContent><w:p>" + field("begin") + field("separate") + "</w:p></w:sdtContent></w:sdt>";
            String end = "<w:sdt><w:sdtContent><w:p>" + field("end") + "</w:p></w:sdtContent></w:sdt>";
            invalidField(p("Before") + start + p("BODY_CONTROL_CACHE") + end + p("After"));
        });
        run("Fields cannot cross unsupported children inside supported runs", () ->
                invalidField("<w:p><w:r><w:t>Before </w:t><x:skip xmlns:x=\"urn:fictional\">"
                        + fieldMarker("begin") + fieldMarker("separate") + "</x:skip><w:t>RUN_CHILD_CACHE</w:t>"
                        + "<x:skip xmlns:x=\"urn:fictional\">" + fieldMarker("end")
                        + "</x:skip><w:t> After</w:t></w:r></w:p>"));
        run("Fields cannot cross unknown paragraph children", () ->
                invalidField("<w:p>" + t("Before ") + "<x:skip xmlns:x=\"urn:fictional\">"
                        + field("begin") + field("separate") + "</x:skip>" + t("UNKNOWN_CHILD_CACHE")
                        + "<x:skip xmlns:x=\"urn:fictional\">" + field("end") + "</x:skip>" + t(" After") + "</w:p>"));
        run("Fields cannot cross omitted rows and omitted cells around an admitted cell", () -> {
            String start = revision("ins", 1, row(cell("<w:p>" + field("begin") + field("separate") + "</w:p>")));
            String end = "<w:sdt><w:sdtContent>" + cell("<w:p>" + field("end") + "</w:p>") + "</w:sdtContent></w:sdt>";
            invalidField(p("Before") + table(start, row(cell(p("TABLE_BOUNDARY_CACHE")), end)) + p("After"));
            invalidField(p("Before") + table(row(cell("<w:p>" + field("begin") + field("separate")
                    + t("SKIPPED_CELL_CACHE") + "</w:p>"), end)) + p("After"));
        });
        run("Fields remain supported in rows exposed through SDT and custom XML wrappers", () -> {
            String beginRow = row(cell("<w:p>" + t("Left") + field("begin") + field("separate")
                    + t("WRAPPED_ROW_CACHE") + "</w:p>"));
            String endRow = row(cell("<w:p>" + t("WRAPPED_CACHE_CONTINUED") + field("end") + t("Right") + "</w:p>"));
            equal("Left\nRight", read(table("<w:sdt><w:sdtContent>" + beginRow + "</w:sdtContent></w:sdt>",
                    "<w:customXml w:element=\"fictional\">" + endRow + "</w:customXml>")));
        });
        run("Complete nested fields are omitted inside a single excluded region", () -> {
            String nested = field("begin") + field("separate") + t("EXCLUDED_OUTER_CACHE")
                    + revision("del", 2, completeField("EXCLUDED_INNER_CACHE")) + field("end");
            equal("Before After", read("<w:p>" + t("Before ") + revision("ins", 1, nested)
                    + t("After") + "</w:p>"));
        });
        run("A self-contained excluded inner field cannot alter a supported outer field", () ->
                equal("Before After", read("<w:p>" + t("Before ") + field("begin") + field("separate")
                        + revision("ins", 1, completeField("ISOLATED_INNER_CACHE")) + t("ISOLATED_OUTER_CACHE")
                        + field("end") + t("After") + "</w:p>")));
        run("An unmatched separator in an excluded region is rejected", () ->
                invalidField("<w:p>" + t("Before ") + revision("del", 1, field("separate")) + t(" After") + "</w:p>"));
        run("Malformed marker attributes in excluded fields are rejected", () -> {
            for (String mark : List.of("<w:fldChar/>", "<w:fldChar fldCharType=\"begin\"/>",
                    "<w:fldChar xmlns:q=\"urn:fictional\" q:fldCharType=\"begin\"/>",
                    fieldMarker("unknown"), fieldMarker("begin") + fieldMarker("separate")
                            + fieldMarker("separate") + fieldMarker("end"))) {
                invalidField("<w:p>" + t("Before ") + revision("ins", 1, "<w:r>" + mark + "</w:r>")
                        + t("After") + "</w:p>");
            }
        });
        run("Choice and Fallback cannot pair field markers with each other", () ->
                invalidField("<w:p>" + t("Before ") + revision("ins", 1,
                        alternate(choice(field("begin") + field("separate") + t("CHOICE_CACHE"))
                                + fallback(field("end")))) + t(" After") + "</w:p>"));
        run("Compatibility alternatives can each contain a complete excluded field", () ->
                equal("Before After", read("<w:p>" + t("Before ") + alternate(
                        choice(completeField("CHOICE_COMPLETE_CACHE")) + fallback(completeField("FALLBACK_COMPLETE_CACHE")))
                        + t("After") + "</w:p>")));
        run("Simple fields isolate their contained complex fields", () -> {
            String start = "<w:fldSimple w:instr=\"DATE\">";
            equal("Before After", read("<w:p>" + t("Before ") + start
                    + completeField("SIMPLE_NESTED_CACHE") + "</w:fldSimple>" + t("After") + "</w:p>"));
            invalidField("<w:p>" + t("Before ") + revision("ins", 1, start + field("begin")
                    + field("separate") + "</w:fldSimple>" + field("end")) + t("After") + "</w:p>");
        });
        run("Text boxes cannot borrow field boundaries from their enclosing story", () -> {
            String box = "<w:r><w:pict><v:shape xmlns:v=\"urn:schemas-microsoft-com:vml\"><v:textbox>"
                    + "<w:txbxContent><w:p>";
            String end = "</w:p></w:txbxContent></v:textbox></v:shape></w:pict></w:r>";
            equal("Before After", read("<w:p>" + t("Before ") + box
                    + completeField("TEXT_BOX_COMPLETE_CACHE") + end + t("After") + "</w:p>"));
            invalidField("<w:p>" + t("Before ") + revision("ins", 1,
                    box + field("begin") + end + field("end")) + t("After") + "</w:p>");
        });
        run("Foreign-namespace fldChar does not participate in field validation", () ->
                equal("Before After", read("<w:p>" + t("Before ") + revision("ins", 1,
                        "<w:r><x:fldChar xmlns:x=\"urn:fictional\" w:fldCharType=\"end\"/></w:r>"
                                + completeField("FOREIGN_MARKER_CACHE")) + t("After") + "</w:p>")));
        run("Ignored header fields do not participate in the main document validation", () -> {
            var f = fixture(p("Main story") + "<w:sectPr><w:headerReference w:type=\"default\" r:id=\"h\"/></w:sectPr>");
            f.wordPart("word/header1.xml", "header", word("hdr", "<w:p>" + field("begin")
                    + t("INDEPENDENT_HEADER_CACHE") + "</w:p>"));
            f.relations(rel("h", R + "header", "header1.xml", null));
            equal("Main story", extract(zip(f.parts)));
        });
        run("Extraction succeeds after rejection of an ambiguous field boundary", () -> {
            invalidField(p("Before") + revision("ins", 1, "<w:p>" + field("begin") + "</w:p>") + p("RECOVERY_CACHE"));
            equal("Next document", read(p("Next document")));
        });

        run("Null, empty and arbitrary input", () -> {
            expect(DocumentExtractionException.Reason.INVALID_DOCX, null);
            expect(DocumentExtractionException.Reason.INVALID_DOCX, new byte[0]);
            expect(DocumentExtractionException.Reason.INVALID_DOCX, bytes("Not a document archive."));
        });
        run("Truncated ZIP and trailing archive bytes are rejected", () -> {
            byte[] d = goodZip();
            expect(DocumentExtractionException.Reason.INVALID_DOCX, Arrays.copyOf(d, d.length - 1));
            expect(DocumentExtractionException.Reason.INVALID_DOCX, Arrays.copyOf(d, d.length + 1));
        });
        run("OPC growth hints accept bounded local zero padding", () -> {
            for (int padding : List.of(256, 512)) {
                byte[] extra = growthHint(padding);
                equal("Readable", extract(withLocalExtra(goodZip(), extra)));
            }
        });
        run("OPC growth hints reject malformed payloads and unsupported placement", () -> {
            byte[] wrongSignature = growthHint(256);
            wrongSignature[4] = 0;
            expect(DocumentExtractionException.Reason.UNSUPPORTED_DOCX, withLocalExtra(goodZip(), wrongSignature));
            byte[] wrongInitial = growthHint(256);
            wrongInitial[6] = 1;
            expect(DocumentExtractionException.Reason.UNSUPPORTED_DOCX, withLocalExtra(goodZip(), wrongInitial));
            byte[] nonzeroPadding = growthHint(256);
            nonzeroPadding[8] = 1;
            expect(DocumentExtractionException.Reason.UNSUPPORTED_DOCX, withLocalExtra(goodZip(), nonzeroPadding));
            expect(DocumentExtractionException.Reason.UNSUPPORTED_DOCX, withLocalExtra(goodZip(), growthHint(513)));
            byte[] shortPayload = {0x20, (byte) 0xa2, 2, 0, 0x28, (byte) 0xa0};
            expect(DocumentExtractionException.Reason.UNSUPPORTED_DOCX, withLocalExtra(goodZip(), shortPayload));
            byte[] duplicate = new byte[2 * growthHint(256).length];
            System.arraycopy(growthHint(256), 0, duplicate, 0, growthHint(256).length);
            System.arraycopy(growthHint(256), 0, duplicate, growthHint(256).length, growthHint(256).length);
            expect(DocumentExtractionException.Reason.UNSUPPORTED_DOCX, withLocalExtra(goodZip(), duplicate));
            byte[] truncated = growthHint(256);
            truncated[2] = (byte) 0xff;
            truncated[3] = (byte) 0xff;
            expect(DocumentExtractionException.Reason.INVALID_DOCX, withLocalExtra(goodZip(), truncated));
            expect(DocumentExtractionException.Reason.UNSUPPORTED_DOCX, zipWithExtraInBothHeaders(growthHint(256)));
            byte[] unknown = growthHint(256);
            unknown[0] = 0x21;
            expect(DocumentExtractionException.Reason.UNSUPPORTED_DOCX, withLocalExtra(goodZip(), unknown));
        });
        run("All mandatory package parts are required", () -> {
            for (String name : List.of(CT, ROOT, MAIN)) {
                var f = fixture(p("Readable"));
                f.parts.remove(name);
                expect(DocumentExtractionException.Reason.INVALID_DOCX, zip(f.parts));
            }
        });
        run("Incorrect main content type and invalid body are rejected", () -> {
            var f = fixture(p("Readable"));
            f.put(CT, string(f.parts.get(CT)).replace(MAIN_TYPE, "application/xml"));
            expect(DocumentExtractionException.Reason.UNSUPPORTED_DOCX, zip(f.parts));
            f = fixture(p("Readable"));
            f.put(MAIN, word("document", "<w:body/><w:body/>"));
            expect(DocumentExtractionException.Reason.INVALID_DOCX, zip(f.parts));
        });
        run("Missing and duplicate main relationships are rejected", () -> {
            var f = fixture(p("Readable"));
            f.put(ROOT, relationships(""));
            expect(DocumentExtractionException.Reason.INVALID_DOCX, zip(f.parts));
            f.put(ROOT, relationships(rel("a", R + "officeDocument", MAIN, null)
                    + rel("b", R + "officeDocument", MAIN, null)));
            expect(DocumentExtractionException.Reason.INVALID_DOCX, zip(f.parts));
        });
        run("Invalid and external main targets are rejected", () -> {
            var f = fixture(p("Readable"));
            f.put(ROOT, relationships(rel("m", R + "officeDocument", "../" + MAIN, null)));
            expect(DocumentExtractionException.Reason.INVALID_DOCX, zip(f.parts));
            f.put(ROOT, relationships(rel("m", R + "officeDocument", "https://example.invalid/main", "External")));
            expect(DocumentExtractionException.Reason.UNSUPPORTED_DOCX, zip(f.parts));
        });
        run("Strict namespace is outside the supported profile", () -> {
            var f = fixture(p("Readable"));
            f.put(MAIN, string(f.parts.get(MAIN)).replace(W, "http://purl.oclc.org/ooxml/wordprocessingml/main"));
            expect(DocumentExtractionException.Reason.UNSUPPORTED_DOCX, zip(f.parts));
        });
        run("Legacy CFB and an actual encrypted Office container are rejected", () -> {
            byte[] cfb = {(byte) 0xd0, (byte) 0xcf, 0x11, (byte) 0xe0, (byte) 0xa1, (byte) 0xb1, 0x1a, (byte) 0xe1};
            expect(DocumentExtractionException.Reason.UNSUPPORTED_DOCX, cfb);
            expect(DocumentExtractionException.Reason.UNSUPPORTED_DOCX, encryptedFixture());
        });
        run("Encrypted ZIP flag and unsupported compression are rejected", () -> {
            byte[] encrypted = goodZip();
            mutateHeader(encrypted, 6, 8, 1, false);
            expect(DocumentExtractionException.Reason.UNSUPPORTED_DOCX, encrypted);
            byte[] method = goodZip();
            mutateHeader(method, 8, 10, 93, true);
            expect(DocumentExtractionException.Reason.UNSUPPORTED_DOCX, method);
        });
        run("Macro-enabled declarations, VBA, ActiveX and OLE are rejected", () -> {
            var f = fixture(p("Readable"));
            f.put(CT, string(f.parts.get(CT)).replace(MAIN_TYPE, "application/vnd.ms-word.document.macroEnabled.main+xml"));
            expect(DocumentExtractionException.Reason.UNSUPPORTED_DOCX, zip(f.parts));
            for (String path : List.of("word/vbaProject.bin", "word/activeX/activeX1.bin",
                    "word/embeddings/oleObject1.bin", "word/embeddings/package1.bin")) {
                f = fixture(p("Readable"));
                f.parts.put(path, bytes("fictional"));
                f.override(path, "application/octet-stream");
                expect(DocumentExtractionException.Reason.UNSUPPORTED_DOCX, zip(f.parts));
            }
            expect(DocumentExtractionException.Reason.UNSUPPORTED_DOCX,
                    zip(fixture(p("Readable") + "<w:p><w:r><w:object/></w:r></w:p>").parts));
        });
        run("Contradictory content declarations, targets and IDs are rejected", () -> {
            var f = fixture(p("Readable"));
            f.override(MAIN, MAIN_TYPE);
            expect(DocumentExtractionException.Reason.INVALID_DOCX, zip(f.parts));
            f = fixture(p("Readable"));
            f.relations(rel("same", R + "hyperlink", "https://example.invalid/a", "External")
                    + rel("same", R + "hyperlink", "https://example.invalid/b", "External"));
            expect(DocumentExtractionException.Reason.INVALID_DOCX, zip(f.parts));
            f = fixture(p("Readable"));
            f.wordPart("word/styles.xml", "styles", word("styles", ""));
            f.relations(rel("wrong", R + "image", "styles.xml", null));
            expect(DocumentExtractionException.Reason.UNSUPPORTED_DOCX, zip(f.parts));
            f = fixture(p("Readable"));
            f.put(ROOT, string(f.parts.get(ROOT)).replace(" Target=", " xmlns:q=\"urn:fictional\" q:Target="));
            expect(DocumentExtractionException.Reason.INVALID_DOCX, zip(f.parts));
        });

        run("Exact and case-colliding ZIP names are rejected", () -> {
            var f = fixture(p("Readable"));
            f.parts.put("word/media/a.png", png());
            f.parts.put("word/media/b.png", png());
            byte[] duplicate = zip(f.parts);
            replaceArchiveName(duplicate, "word/media/b.png", "word/media/a.png");
            expect(DocumentExtractionException.Reason.INVALID_DOCX, duplicate);
            replaceArchiveName(duplicate, "word/media/a.png", "word/media/A.png", 1);
            expect(DocumentExtractionException.Reason.INVALID_DOCX, duplicate);
        });
        run("Traversal, aliases, absolute, drive, slash and encoded names are rejected", () -> {
            for (String name : List.of("../unsafe.xml", "word/./x.xml", "word/media//x.png", "/unsafe.xml",
                    "C:/unsafe.xml", "word\\unsafe.xml", "word/%2e.xml", "word/a\u0001.xml", "word/media/",
                    "word/media/caf\u00e9.png", "word/media/cafe\u0301.png")) {
                var f = fixture(p("Readable"));
                f.parts.put(name, bytes("fictional"));
                expect(DocumentExtractionException.Reason.INVALID_DOCX, zip(f.parts));
            }
        });
        run("Local header consistency and actual CRC are checked", () -> {
            byte[] local = goodZip();
            le(local).putShort(8, (short) 0);
            expect(DocumentExtractionException.Reason.INVALID_DOCX, local);
            byte[] crc = zip(fixture(p("Readable")).parts, Set.of(CT));
            ByteBuffer header = le(crc);
            crc[30 + Short.toUnsignedInt(header.getShort(26)) + Short.toUnsignedInt(header.getShort(28))] ^= 1;
            expect(DocumentExtractionException.Reason.INVALID_DOCX, crc);
        });
        run("Declared size must match actual inflation", () -> {
            byte[] archive = zip(fixture(p("Readable")).parts, Set.of(CT));
            ByteBuffer buffer = le(archive);
            int central = central(archive);
            buffer.putInt(22, buffer.getInt(22) - 1);
            buffer.putInt(central + 24, buffer.getInt(central + 24) - 1);
            expect(DocumentExtractionException.Reason.INVALID_DOCX, archive);
        });
        run("Single-disk classic archive structure is required", () -> {
            byte[] multidisk = goodZip();
            le(multidisk).putShort(multidisk.length - 18, (short) 1);
            expect(DocumentExtractionException.Reason.UNSUPPORTED_DOCX, multidisk);
            byte[] zip64 = goodZip();
            le(zip64).putInt(central(zip64) + 20, -1);
            expect(DocumentExtractionException.Reason.UNSUPPORTED_DOCX, zip64);
        });
        run("Original-byte limit is inclusive", () -> {
            int limit = DocxTextExtractor.MAX_INPUT;
            byte[] exact = largeStoredFixture(limit, "Readable");
            equal(limit, exact.length);
            equal("Readable", extract(exact));
            byte[] over = largeStoredFixture(limit + 1, "Readable");
            equal(limit + 1, over.length);
            expect(DocumentExtractionException.Reason.DOCX_INPUT_LIMIT, over);
        });
        run("128 entries pass and 129 fail", () -> {
            var f = fixture(p("Readable"));
            byte[] image = png();
            for (int i = 0; i < 125; i++) { f.parts.put("word/media/img" + i + ".png", image); }
            equal("Readable", extract(zip(f.parts)));
            f.parts.put("word/media/extra.png", image);
            expect(DocumentExtractionException.Reason.DOCX_ARCHIVE_LIMIT, zip(f.parts));
        });
        run("Per-entry limit also counts ignored members", () -> {
            var f = fixture(p("Readable"));
            f.parts.put("word/media/large.png", paddedPng(2_097_152));
            equal("Readable", extract(zip(f.parts)));
            f.parts.put("word/media/large.png", paddedPng(2_097_153));
            expect(DocumentExtractionException.Reason.DOCX_ARCHIVE_LIMIT, zip(f.parts));
        });
        run("Aggregate inflated limit also counts ignored members", () -> {
            var f = fixture(p("Readable"));
            int remaining = 8_388_608 - f.parts.values().stream().mapToInt(a -> a.length).sum();
            byte[] full = paddedPng(2_097_152);
            for (int i = 0; i < 3; i++) {
                f.parts.put("word/media/img" + i + ".png", full);
                remaining -= full.length;
            }
            f.parts.put("word/media/final.png", paddedPng(remaining));
            equal("Readable", extract(zip(f.parts)));
            f.parts.put("word/media/final.png", paddedPng(remaining + 1));
            expect(DocumentExtractionException.Reason.DOCX_ARCHIVE_LIMIT, zip(f.parts));
        });
        run("Inflation limit wins before checksum or trailing-data validation", () -> {
            var f = fixture(p("Readable"));
            f.parts.put("word/media/oversized.png", paddedPng(3_000_000));
            byte[] archive = zip(f.parts);
            ByteBuffer b = le(archive);
            int record = central(archive);
            for (int i = 1; i < f.parts.size(); i++) { record += 46 + Short.toUnsignedInt(b.getShort(record + 28)); }
            int local = b.getInt(record + 42);
            int descriptor = local + 30 + Short.toUnsignedInt(b.getShort(local + 26)) + b.getInt(record + 20);
            b.putInt(record + 16, 1);
            b.putInt(descriptor + 4, 1);
            expect(DocumentExtractionException.Reason.DOCX_ARCHIVE_LIMIT, archive);
        });

        run("Malformed main and ignored XML fail preflight", () -> {
            var f = fixture(p("Readable"));
            f.put(MAIN, "<not-closed");
            expect(DocumentExtractionException.Reason.INVALID_DOCX, zip(f.parts));
            f = fixture(p("Readable"));
            f.wordPart("word/styles.xml", "styles", "<not-closed");
            expect(DocumentExtractionException.Reason.INVALID_DOCX, zip(f.parts));
        });
        run("Internal/external DTDs, external entities and expansion are rejected", () -> {
            for (String declaration : List.of("<!DOCTYPE w:document [<!ELEMENT unused EMPTY>]>",
                    "<!DOCTYPE w:document SYSTEM 'urn:fictional:blocked'>",
                    "<!DOCTYPE w:document [<!ENTITY marker SYSTEM 'urn:fictional:blocked'>]>",
                    "<!DOCTYPE w:document [<!ENTITY tiny 'a'><!ENTITY marker '&tiny;&tiny;'>]>")) {
                var f = fixture(p("Readable"));
                f.put(MAIN, declaration + string(f.parts.get(MAIN)));
                expect(DocumentExtractionException.Reason.UNSUPPORTED_DOCX, zip(f.parts));
            }
        });
        run("External processing directives and XInclude are rejected", () -> {
            var f = fixture(p("Readable"));
            f.put(MAIN, "<?xml-stylesheet href='urn:fictional:blocked'?>" + string(f.parts.get(MAIN)));
            expect(DocumentExtractionException.Reason.UNSUPPORTED_DOCX, zip(f.parts));
            expect(DocumentExtractionException.Reason.UNSUPPORTED_DOCX,
                    zip(fixture(p("Readable") + "<xi:include xmlns:xi=\"http://www.w3.org/2001/XInclude\""
                            + " href=\"urn:fictional:blocked\"/>").parts));
        });
        run("Predefined XML escapes and numeric references are accepted", () -> {
            equal("A & B < C > \"' 😀", read(p("A &amp; B &lt; C &gt; &quot;&apos; &#x1F600;")));
        });
        run("XML nesting depth accepts 64 and rejects 65", () -> {
            equal("Readable", read(p("Readable") + "<x>".repeat(62) + "</x>".repeat(62)));
            expect(DocumentExtractionException.Reason.DOCX_XML_LIMIT,
                    zip(fixture(p("Readable") + "<x>".repeat(63) + "</x>".repeat(63)).parts));
        });
        run("XML attribute count includes namespace declarations", () -> {
            StringBuilder element = new StringBuilder("<x xmlns:q=\"urn:test\"");
            for (int i = 0; i < 63; i++) { element.append(" a").append(i).append("=\"1\""); }
            equal("Readable", read(p("Readable") + element + "/>"));
            expect(DocumentExtractionException.Reason.DOCX_XML_LIMIT,
                    zip(fixture(p("Readable") + element + " extra=\"1\"/>").parts));
        });
        run("XML qualified names accept 256 UTF-16 units and reject 257", () -> {
            String local = "x".repeat(254);
            equal("Readable", read(p("Readable") + "<q:" + local + " xmlns:q=\"urn:test\"/>"));
            expect(DocumentExtractionException.Reason.DOCX_XML_LIMIT,
                    zip(fixture(p("Readable") + "<q:" + local + "y xmlns:q=\"urn:test\"/>").parts));
        });
        run("XML event budget is aggregate and inclusive", () -> {
            var f = fixture(p("Readable"));
            f.wordPart("word/styles.xml", "styles", word("styles", ""));
            int filler = 200_000 - xmlEvents(f.parts);
            f.put("word/styles.xml", word("styles", "<!---->".repeat(filler)));
            equal(200_000, xmlEvents(f.parts));
            equal("Readable", extract(zip(f.parts)));
            f.put("word/styles.xml", word("styles", "<!---->".repeat(filler + 1)));
            expect(DocumentExtractionException.Reason.DOCX_XML_LIMIT, zip(f.parts));
        });

        run("Text output limit includes UTF-16 units and separators", () -> {
            String content = letters(199_997) + "😀";
            equal(200_000, read(p(content) + p("")).length());
            expect(DocumentExtractionException.Reason.DOCX_TEXT_LIMIT, zip(fixture(p(content) + p("x")).parts));
        });
        run("Token limit counts stop words and is inclusive", () -> {
            String content = "a ".repeat(50_000);
            equal(50_000, new TextProcessor().tokenize(read(p(content))).size());
            expect(DocumentExtractionException.Reason.DOCX_TOKEN_LIMIT, zip(fixture(p(content + "a")).parts));
        });
        run("Empty, whitespace, replacement and image-only text is meaningless", () -> {
            for (String text : List.of("", " \t ", "\ufffd", "\ufeff")) {
                expect(DocumentExtractionException.Reason.DOCX_NO_MEANINGFUL_TEXT, zip(fixture(p(text)).parts));
            }
            var f = fixture("<w:p><w:r><w:drawing/></w:r></w:p>");
            f.parts.put("word/media/image1.png", png());
            f.relations(rel("image", R + "image", "media/image1.png", null));
            expect(DocumentExtractionException.Reason.DOCX_NO_MEANINGFUL_TEXT, zip(f.parts));
        });
        run("Punctuation and symbols alone are meaningful", () -> equal("!? §", read(p("!? §"))));
        run("Normalization crosses text fragments and preserves real separators", () -> {
            equal("a\nb\nc\nd\n e\n\nf\n",
                    read("<w:p>" + t("\ufeff\ufeffa&#13;") + t("&#10;b\u0085c\u2028d\u2029 e&#13;")
                            + "<w:r><w:br/><w:t>f</w:t></w:r></w:p>"
                            + p("")));
            var text = new DocxTextExtractor.CanonicalText();
            text.write("before\u007f\r");
            text.separator('\n');
            text.write("after");
            equal("before \n\nafter", text.finish());
            String acrossChunks = letters(1023) + "😀";
            equal(acrossChunks, read(p(acrossChunks)));
        });
        run("Canonical UTF-16 helper rejects NUL and isolated surrogates", () -> {
            for (String invalid : List.of("x\0", "\udc00", "\ud800", "\ud800X")) {
                try {
                    var text = new DocxTextExtractor.CanonicalText();
                    text.write(invalid);
                    text.finish();
                    throw new AssertionError("Unexpected successful canonicalization");
                } catch (DocumentExtractionException e) {
                    equal(DocumentExtractionException.Reason.INVALID_DOCX, e.reason());
                }
            }
            var text = new DocxTextExtractor.CanonicalText();
            text.write("\ud83d");
            text.write("\ude00");
            equal("😀", text.finish());
        });
        run("Validated highly compressible text is extracted without a second inflation", () -> {
            byte[] latter = zip(fixture(p("a".repeat(190_000))).parts);
            equal("a".repeat(190_000), extract(latter));
            equal("Readable", extract(goodZip()));
        });
        run("Repeated compressed success and late failure leave no owned files", () -> {
            Path temp = Path.of(System.getProperty("java.io.tmpdir"));
            List<String> before = names(temp);
            var metadata = fixture(p("Readable"));
            metadata.put(CT, string(metadata.parts.get(CT)).replace("</Types>",
                    "<!--" + "a".repeat(190_000) + "--></Types>"));
            byte[] compressedMetadata = zip(metadata.parts);
            byte[] compressedText = zip(fixture(p("a".repeat(190_000))).parts);
            byte[] late = zip(fixture(p("Readable") + "<w:p>" + field("begin") + "</w:p>").parts);
            for (int i = 0; i < 3; i++) {
                equal("Readable", extract(goodZip()));
                equal("Readable", extract(compressedMetadata));
                equal("a".repeat(190_000), extract(compressedText));
                expect(DocumentExtractionException.Reason.INVALID_DOCX, late);
            }
            equal("Readable", extract(goodZip()));
            equal(before, names(temp));
        });

        fontAwareChecks();
        System.out.printf("DOCX extraction: total passed: %d; total failed: %d; total skipped: 0%n", passed, failed);
        if (failed != 0) { System.exit(1); }
    }

    private static final String LEGACY_FONT = "<w:rFonts w:ascii=\"SutonnyMJ\" w:hAnsi=\"SutonnyMJ\"/>";
    private static final String OTHER_FONT = "<w:rFonts w:ascii=\"Calibri\" w:hAnsi=\"Calibri\"/>";

    private static void fontAwareChecks() {
        run("DOCX document-bound discovery and explicit selection", () -> {
            byte[] original = zip(fixture("<w:p>" + fontRun(LEGACY_FONT, "Avwg")
                    + fontRun(OTHER_FONT, " English ") + fontRun(LEGACY_FONT, "Kjg") + "</w:p>").parts);
            var found = DocxBijoySelection.discover(original);
            equal(List.of("Avwg", "Kjg"), found.groups());
            var selection = new DocxBijoySelection.Selection(found.binding(), DocxBijoySelection.CONVERTER_VERSION,
                    List.of(0));
            equal("\u0986\u09ae\u09bf English Kjg", DocxBijoySelection.extract(original, selection));
            byte[] changed = zip(fixture("<w:p>" + fontRun(LEGACY_FONT, "Kjg") + "</w:p>").parts);
            try { DocxBijoySelection.extract(changed, selection); throw new AssertionError("Expected stale binding"); }
            catch (IllegalArgumentException expected) { }
            try { new DocxBijoySelection.Selection(found.binding(), "other", List.of(0)); throw new AssertionError(); }
            catch (IllegalArgumentException expected) { }
            try { new DocxBijoySelection.Selection(found.binding(), DocxBijoySelection.CONVERTER_VERSION, List.of(0, 0)); throw new AssertionError(); }
            catch (IllegalArgumentException expected) { }
            try { DocxBijoySelection.extract(original,
                    new DocxBijoySelection.Selection(found.binding(), DocxBijoySelection.CONVERTER_VERSION, List.of(2))); throw new AssertionError(); }
            catch (IllegalArgumentException expected) { }
        });
        run("Font aware: actual Bijoy converter with explicit selected split runs", () -> {
            var f = fixture("<w:p>" + fontRun(LEGACY_FONT, "Av") + fontRun(LEGACY_FONT + "<w:b/>", "wg")
                    + fontRun(OTHER_FONT, " English ") + fontRun(OTHER_FONT, "\u09ac\u09be\u0982\u09b2\u09be")
                    + fontRun(LEGACY_FONT, " Kjg") + "</w:p>");
            byte[] archive = zip(f.parts);
            byte[] original = archive.clone();
            equal("Avwg English \u09ac\u09be\u0982\u09b2\u09be Kjg", extract(archive));
            equal("\u0986\u09ae\u09bf English \u09ac\u09be\u0982\u09b2\u09be \u0995\u09b2\u09ae",
                    DocxTextExtractor.extract(archive, DocxTextExtractor.LegacyConversion.bijoy2000(s -> true)));
            equal("Avwg English \u09ac\u09be\u0982\u09b2\u09be Kjg",
                    DocxTextExtractor.extract(archive, DocxTextExtractor.LegacyConversion.bijoy2000(s -> false)));
            check(Arrays.equals(original, archive), "Caller byte array changed");
        });
        run("Font aware: actual converter rejects unsupported selected glyph", () -> {
            byte[] archive = zip(fixture("<w:p>" + fontRun(LEGACY_FONT, "Avwg\u00b6\u263a") + "</w:p>").parts);
            expectConversion(DocumentExtractionException.Reason.DOCX_CONVERSION_FAILURE, archive,
                    DocxTextExtractor.LegacyConversion.bijoy2000(s -> true));
        });
        run("Font aware: default, explicit selection, split runs and mixed text", () -> {
            String bangla = "\u09AC\u09BE\u0982\u09B2\u09BE";
            var archive = zip(fixture("<w:p>" + fontRun(LEGACY_FONT, "a")
                    + fontRun(LEGACY_FONT + "<w:b/>", "b") + fontRun(OTHER_FONT, "English")
                    + fontRun(LEGACY_FONT, bangla) + fontRun(LEGACY_FONT, "English") + "</w:p>").parts);
            var original = archive.clone();
            var calls = new java.util.ArrayList<String>();
            equal("abEnglish" + bangla + "English", extract(archive));
            equal("[ab]English" + bangla + "English", DocxTextExtractor.extract(archive,
                    synthetic(calls, "ab"::equals)));
            equal(List.of("ab"), calls);
            check(Arrays.equals(original, archive), "Caller byte array changed");
        });
        run("Font aware: paragraph and character inheritance with direct override", () -> {
            var f = fixture("<w:p><w:pPr><w:pStyle w:val=\"Child\"/></w:pPr>" + t("a")
                    + fontRun(OTHER_FONT, "English")
                    + fontRun("<w:rStyle w:val=\"LegacyChild\"/>", "b") + "</w:p>"
                    + "<w:p>" + fontRun("<w:rStyle w:val=\"LegacyChild\"/>", "c")
                    + fontRun("<w:rStyle w:val=\"Hidden\"/>" + LEGACY_FONT, "Inherited") + "</w:p>");
            addStyles(f, style("paragraph", "Base", "", LEGACY_FONT)
                    + style("paragraph", "Child", "Base", "")
                    + style("character", "LegacyBase", "", LEGACY_FONT)
                    + style("character", "LegacyChild", "LegacyBase", "")
                    + style("character", "Hidden", "LegacyBase", "<w:vanish/>"));
            equal("[a]English[b]\n[c]Inherited", DocxTextExtractor.extract(zip(f.parts),
                    synthetic(new java.util.ArrayList<>(), s -> true)));
        });
        run("Font aware: defaults and unresolved theme and style boundaries", () -> {
            var f = fixture("<w:p>" + t("a") + fontRun("<w:rStyle w:val=\"Missing\"/>" + LEGACY_FONT, "b")
                    + fontRun("<w:rFonts w:ascii=\"SutonnyMJ\" w:asciiTheme=\"minorHAnsi\"/>", "c")
                    + fontRun("<w:rStyle w:val=\"Cycle\"/>" + LEGACY_FONT, "d") + t("e") + "</w:p>");
            addStyles(f, "<w:docDefaults><w:rPrDefault><w:rPr>" + LEGACY_FONT
                    + "</w:rPr></w:rPrDefault></w:docDefaults>" + style("character", "Cycle", "Cycle", ""));
            equal("[a]bcd[e]", DocxTextExtractor.extract(zip(f.parts),
                    synthetic(new java.util.ArrayList<>(), s -> true)));
        });
        run("Font aware: paragraphs, cells, hidden runs, fields and excluded siblings break groups", () -> {
            String a = fontRun(LEGACY_FONT, "a");
            String b = fontRun(LEGACY_FONT, "b");
            var f = fixture("<w:p>" + a + fontRun(LEGACY_FONT + "<w:vanish/>", "hidden") + b
                    + "<w:ins w:id=\"1\">" + a + "</w:ins>" + a
                    + field("begin") + field("separate") + a + field("end") + b + "</w:p>"
                    + "<w:p>" + a + "</w:p>" + table(row(cell("<w:p>" + a + "</w:p>"),
                    cell("<w:p>" + b + "</w:p>"))));
            var calls = new java.util.ArrayList<String>();
            equal("[a][b][a][b]\n[a]\n[a]\t[b]", DocxTextExtractor.extract(zip(f.parts), synthetic(calls, s -> true)));
            equal(List.of("a", "b", "a", "b", "a", "a", "b"), calls);
        });
        run("Font aware: malformed fields do not invoke conversion", () -> {
            var archive = zip(fixture("<w:p>" + fontRun(LEGACY_FONT, "a") + field("begin") + "</w:p>").parts);
            var calls = new java.util.ArrayList<String>();
            expectConversion(DocumentExtractionException.Reason.INVALID_DOCX, archive, synthetic(calls, s -> true));
            equal(List.of(), calls);
        });
        run("Font aware: ambiguous font metadata and incompatible eligible fonts", () -> {
            var archive = zip(fixture("<w:p>" + fontRun(LEGACY_FONT, "a")
                    + fontRun("<w:rFonts w:ascii=\"SutonnyMJ\"/>", "b")
                    + fontRun(LEGACY_FONT + OTHER_FONT, "c") + "</w:p>").parts);
            equal("[a][b]c", DocxTextExtractor.extract(archive, synthetic(new java.util.ArrayList<>(), s -> true)));
        });
        run("Font aware: unresolved mapping output is rejected", () -> {
            var archive = zip(fixture("<w:p>" + fontRun(LEGACY_FONT, "a") + "</w:p>").parts);
            for (var kind : List.of(VersionedLegacyMapping.Kind.UNKNOWN, VersionedLegacyMapping.Kind.UNSUPPORTED)) {
                var conversion = new DocxTextExtractor.LegacyConversion(LegacyEncoding.BIJOY_52,
                        (text, from, to, variant) -> new ConversionResult(text, "synthetic",
                                List.of(new ConversionResult.Issue(from, to, kind))), s -> true);
                expectConversion(DocumentExtractionException.Reason.DOCX_CONVERSION_FAILURE, archive, conversion);
            }
            for (BijoyConverter converter : List.<BijoyConverter>of(
                    (text, from, to, variant) -> new ConversionResult("\uD800", "synthetic", List.of()),
                    (text, from, to, variant) -> { throw new IllegalArgumentException("Unsupported variant"); })) {
                expectConversion(DocumentExtractionException.Reason.DOCX_CONVERSION_FAILURE, archive,
                        new DocxTextExtractor.LegacyConversion(LegacyEncoding.BIJOY_52, converter, s -> true));
            }
        });
    }

    private static DocxTextExtractor.LegacyConversion synthetic(List<String> calls,
            java.util.function.Predicate<String> select) {
        return new DocxTextExtractor.LegacyConversion(LegacyEncoding.BIJOY_52, (text, from, to, variant) -> {
            equal(LegacyEncoding.BIJOY_52, variant);
            equal(text, text.substring(from, to));
            calls.add(text);
            return new ConversionResult("[" + text + "]", "synthetic", List.of());
        }, select);
    }

    private static String fontRun(String properties, String text) {
        return "<w:r><w:rPr>" + properties + "</w:rPr><w:t>" + text + "</w:t></w:r>";
    }

    private static String style(String type, String id, String base, String properties) {
        return "<w:style w:type=\"" + type + "\" w:styleId=\"" + id + "\">"
                + (base.isEmpty() ? "" : "<w:basedOn w:val=\"" + base + "\"/>")
                + "<w:rPr>" + properties + "</w:rPr></w:style>";
    }

    private static void addStyles(Fixture f, String styles) {
        f.wordPart("word/styles.xml", "styles", word("styles", styles));
        f.relations(rel("style", R + "styles", "styles.xml", null));
    }

    private static void expectConversion(DocumentExtractionException.Reason reason, byte[] input,
            DocxTextExtractor.LegacyConversion conversion) throws Exception {
        try {
            DocxTextExtractor.extract(input, conversion);
            throw new AssertionError("Expected " + reason);
        } catch (DocumentExtractionException failure) {
            equal(reason, failure.reason());
        }
    }

    private static void run(String name, Check check) {
        try {
            check.run();
            passed++;
            System.out.println("PASS: " + name);
        } catch (Exception | AssertionError e) {
            failed++;
            System.out.println("FAIL: " + name + " - " + e);
            e.printStackTrace(System.out);
        }
    }

    private static void equal(Object expected, Object actual) {
        if (!expected.equals(actual)) { throw new AssertionError("Expected <" + expected + ">, actual <" + actual + ">"); }
    }

    private static void check(boolean result, String message) {
        if (!result) { throw new AssertionError(message); }
    }

    private static void expect(DocumentExtractionException.Reason reason, byte[] input) throws Exception {
        try {
            extract(input);
            throw new AssertionError("Expected " + reason);
        } catch (DocumentExtractionException failure) {
            equal(reason, failure.reason());
            equal(new DocumentExtractionException(reason).getMessage(), failure.getMessage());
            check(failure.getCause() == null && failure.getSuppressed().length == 0, "Leaked parser diagnostics");
        }
    }

    private static String extract(byte[] archive) throws DocumentExtractionException {
        return DocxTextExtractor.extract(archive);
    }

    private static String read(String body) throws Exception { return extract(zip(fixture(body).parts)); }
    static byte[] documentWithText(String text) throws IOException {
        return zip(fixture(p(text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"))).parts);
    }

    static byte[] bijoyManagedFixture(String legacyText) throws IOException {
        return zip(fixture("<w:p>" + fontRun(LEGACY_FONT, legacyText)
                + fontRun(OTHER_FONT, " English বাংলা") + "</w:p>").parts);
    }

    static byte[] bijoyCapacityFixture(int paragraphs, boolean mixed) throws IOException {
        var body = new StringBuilder();
        if (mixed) { body.append(p("Synthetic institutional notice")); }
        for (int i = 0; i < paragraphs; i++) {
            body.append("<w:p>").append(fontRun(LEGACY_FONT, "Avwg eB cwo|"));
            if (mixed) {
                body.append(fontRun(OTHER_FONT, " বাংলা English section " + (i + 1)));
            }
            body.append("</w:p>");
        }
        return zip(fixture(body.toString()).parts);
    }

    static byte[] largeStoredFixture(int size, String text) throws IOException {
        var f = fixture(p(text));
        var stored = new java.util.HashSet<String>();
        int count = (size + 1_999_999) / 2_000_000;
        for (int index = 0; index < count; index++) {
            String name = "word/media/fixture" + index + ".png";
            f.parts.put(name, sizedPng(128));
            f.relations(rel("fixture" + index, R + "image", "media/fixture" + index + ".png", null));
            stored.add(name);
        }
        int remaining = size - zip(f.parts, stored).length;
        for (String name : new java.util.TreeSet<>(stored)) {
            int added = Math.min(remaining, 2_000_000 - 128);
            f.parts.put(name, sizedPng(128 + added));
            remaining -= added;
        }
        if (remaining != 0) { throw new IllegalArgumentException("Fixture size cannot be represented"); }
        return zip(f.parts, stored);
    }

    // Keep PNGs valid by putting deterministic filler in an ancillary chunk before IEND.
    private static byte[] sizedPng(int size) throws IOException {
        byte[] base = png();
        int length = size - base.length - 12;
        byte[] payload = new byte[length];
        var result = new ByteArrayOutputStream(size);
        var out = new java.io.DataOutputStream(result);
        out.write(base, 0, base.length - 12);
        out.writeInt(length);
        byte[] type = {'r', 'a', 'N', 'd'};
        out.write(type);
        out.write(payload);
        var crc = new java.util.zip.CRC32();
        crc.update(type);
        crc.update(payload);
        out.writeInt((int) crc.getValue());
        out.write(base, base.length - 12, 12);
        return result.toByteArray();
    }

    static byte[] capacityPaddedFixture(int size, boolean stored) throws IOException {
        var f = fixture(p("Synthetic notice"));
        String pic = "word/media/padding.png";
        if (stored) {
            f.parts.put(pic, paddedPng(32));
            size += 32 - zip(f.parts, Set.of(pic)).length;
        }
        f.parts.put(pic, paddedPng(size));
        return zip(f.parts, stored ? Set.of(pic) : Set.of());
    }

    static byte[] bijoyPreviewFixture(String first, String second) throws IOException {
        return zip(fixture("<w:p>" + fontRun(LEGACY_FONT, first.substring(0, 2))
                + fontRun(LEGACY_FONT + "<w:b/>", first.substring(2))
                + fontRun(OTHER_FONT, " English বাংলা ") + fontRun(LEGACY_FONT, second) + "</w:p>").parts);
    }

    private static byte[] goodZip() throws Exception { return zip(fixture(p("Readable")).parts); }
    private static byte[] growthHint(int padding) {
        byte[] extra = new byte[padding + 8];
        ByteBuffer b = ByteBuffer.wrap(extra).order(ByteOrder.LITTLE_ENDIAN);
        b.putShort((short) 0xa220).putShort((short) (padding + 4))
                .putShort((short) 0xa028).putShort((short) padding);
        return extra;
    }

    private static byte[] withLocalExtra(byte[] original, byte[] extra) {
        ByteBuffer old = ByteBuffer.wrap(original).order(ByteOrder.LITTLE_ENDIAN);
        int end = original.length - 22;
        int central = old.getInt(end + 16);
        int firstExtra = 30 + Short.toUnsignedInt(old.getShort(26));
        if (old.getShort(28) != 0) { throw new AssertionError("Fixture has an existing local extra"); }
        byte[] result = new byte[original.length + extra.length];
        System.arraycopy(original, 0, result, 0, firstExtra);
        System.arraycopy(extra, 0, result, firstExtra, extra.length);
        System.arraycopy(original, firstExtra, result, firstExtra + extra.length, original.length - firstExtra);
        ByteBuffer changed = ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN);
        changed.putShort(28, (short) extra.length);
        changed.putInt(end + extra.length + 16, central + extra.length);
        int offset = central + extra.length;
        while (offset < end + extra.length) {
            int local = changed.getInt(offset + 42);
            if (local != 0) { changed.putInt(offset + 42, local + extra.length); }
            offset += 46 + Short.toUnsignedInt(changed.getShort(offset + 28))
                    + Short.toUnsignedInt(changed.getShort(offset + 30))
                    + Short.toUnsignedInt(changed.getShort(offset + 32));
        }
        return result;
    }

    private static byte[] zipWithExtraInBothHeaders(byte[] extra) throws IOException {
        var output = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(output, StandardCharsets.UTF_8)) {
            for (var part : fixture(p("Readable")).parts.entrySet()) {
                var entry = new ZipEntry(part.getKey());
                entry.setTimeLocal(java.time.LocalDateTime.of(2025, 1, 1, 0, 0));
                if (part.getKey().equals(CT)) { entry.setExtra(extra); }
                zip.putNextEntry(entry);
                zip.write(part.getValue());
                zip.closeEntry();
            }
        }
        return output.toByteArray();
    }
    private static byte[] bytes(String text) { return text.getBytes(StandardCharsets.UTF_8); }
    private static String string(byte[] text) { return new String(text, StandardCharsets.UTF_8); }
    private static String t(String text) { return "<w:r><w:t xml:space=\"preserve\">" + text + "</w:t></w:r>"; }
    private static String p(String text) { return "<w:p>" + t(text) + "</w:p>"; }
    private static String table(String... rows) { return "<w:tbl>" + String.join("", rows) + "</w:tbl>"; }
    private static String row(String... cells) { return "<w:tr>" + String.join("", cells) + "</w:tr>"; }
    private static String cell(String body) { return "<w:tc>" + body + "</w:tc>"; }
    private static String fieldMarker(String type) { return "<w:fldChar w:fldCharType=\"" + type + "\"/>"; }
    private static String field(String type) { return "<w:r>" + fieldMarker(type) + "</w:r>"; }
    private static String hiddenField(String type) {
        return "<w:r><w:rPr><w:vanish/></w:rPr>" + fieldMarker(type) + "</w:r>";
    }
    private static String completeField(String cache) {
        return field("begin") + field("separate") + t(cache) + field("end");
    }
    private static String revision(String tag, int id, String content) {
        return "<w:" + tag + " w:id=\"" + id + "\" w:author=\"Fictional\">" + content + "</w:" + tag + ">";
    }
    private static String alternate(String branches) {
        return "<mc:AlternateContent xmlns:mc=\"http://schemas.openxmlformats.org/markup-compatibility/2006\""
                + " xmlns:x=\"urn:fictional\">" + branches + "</mc:AlternateContent>";
    }
    private static String choice(String content) { return "<mc:Choice Requires=\"x\">" + content + "</mc:Choice>"; }
    private static String fallback(String content) { return "<mc:Fallback>" + content + "</mc:Fallback>"; }
    private static void invalidField(String body) throws Exception {
        expect(DocumentExtractionException.Reason.INVALID_DOCX, zip(fixture(body).parts));
    }

    private static String word(String root, String content) {
        return "<w:" + root + " xmlns:w=\"" + W + "\" xmlns:r=\"" + R.substring(0, R.length() - 1)
                + "\">" + content + "</w:" + root + ">";
    }

    private static String relationships(String entries) { return "<Relationships xmlns=\"" + P + "\">" + entries + "</Relationships>"; }

    private static String rel(String id, String type, String target, String mode) {
        return "<Relationship Id=\"" + id + "\" Type=\"" + type + "\" Target=\"" + target + "\""
                + (mode == null ? "" : " TargetMode=\"" + mode + "\"") + "/>";
    }

    private static Fixture fixture(String body) {
        var f = new Fixture();
        f.put(CT, "<Types xmlns=\"" + TYPES + "\"><Default Extension=\"rels\" "
                + "ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>"
                + "<Default Extension=\"png\" ContentType=\"image/png\"/></Types>");
        f.override(MAIN, MAIN_TYPE);
        f.put(ROOT, relationships(rel("main", R + "officeDocument", MAIN, null)));
        f.put(MAIN, word("document", "<w:body>" + body + "</w:body>"));
        return f;
    }

    private static final class Fixture {
        final Map<String, byte[]> parts = new LinkedHashMap<>();
        void put(String path, String data) { parts.put(path, bytes(data)); }
        void override(String path, String type) {
            put(CT, string(parts.get(CT)).replace("</Types>",
                    "<Override PartName=\"/" + path + "\" ContentType=\"" + type + "\"/></Types>"));
        }
        void wordPart(String path, String type, String content) {
            override(path, WORD_TYPE + type + "+xml");
            put(path, content);
        }
        void relations(String content) { put(DOC_RELS, relationships(content)); }
    }

    private static byte[] zip(Map<String, byte[]> parts) throws IOException { return zip(parts, Set.of()); }

    private static byte[] zip(Map<String, byte[]> parts, Set<String> stored) throws IOException {
        var output = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(output, StandardCharsets.UTF_8)) {
            for (var part : parts.entrySet()) {
                var entry = new ZipEntry(part.getKey());
                entry.setTimeLocal(java.time.LocalDateTime.of(2025, 1, 1, 0, 0));
                if (stored.contains(part.getKey())) {
                    var crc = new CRC32();
                    crc.update(part.getValue());
                    entry.setMethod(ZipEntry.STORED);
                    entry.setSize(part.getValue().length);
                    entry.setCrc(crc.getValue());
                }
                zip.putNextEntry(entry);
                zip.write(part.getValue());
                zip.closeEntry();
            }
        }
        return output.toByteArray();
    }

    private static byte[] poiDocument() throws IOException {
        var output = new ByteArrayOutputStream();
        try (var doc = new XWPFDocument()) {
            var p = doc.createParagraph();
            p.createRun().setText("IIT ");
            p.createRun().setText("Notice");
            doc.createParagraph().createRun().setText("Second line");
            doc.write(output);
        }
        return output.toByteArray();
    }

    private static byte[] encryptedFixture() throws Exception {
        var output = new ByteArrayOutputStream();
        Path fixtureCache = Path.of(System.getProperty("java.io.tmpdir"), "poifiles");
        boolean existed = Files.exists(fixtureCache);
        // The fixture encryptor spools a temporary file. Extraction itself never calls it.
        try (var fs = new POIFSFileSystem()) {
            var encryptor = new EncryptionInfo(EncryptionMode.standard).getEncryptor();
            encryptor.confirmPassword("Fictional fixture");
            try (var stream = encryptor.getDataStream(fs)) { stream.write(goodZip()); }
            fs.writeFilesystem(output);
        } finally {
            if (!existed) { Files.deleteIfExists(fixtureCache); }
        }
        return output.toByteArray();
    }

    private static byte[] png() throws IOException {
        var output = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB), "png", output);
        return output.toByteArray();
    }

    private static byte[] paddedPng(int size) throws IOException {
        byte[] block = new byte[24_576];
        new Random(19).nextBytes(block);
        byte[] data = new byte[size];
        for (int i = 0; i < data.length; i++) { data[i] = block[i % block.length]; }
        byte[] png = png();
        System.arraycopy(png, 0, data, 0, Math.min(png.length, size));
        return data;
    }

    private static String letters(int count) {
        var random = new Random(41);
        var out = new StringBuilder(count);
        for (int i = 0; i < count; i++) { out.append((char) ('a' + random.nextInt(26))); }
        return out.toString();
    }

    private static ByteBuffer le(byte[] bytes) { return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN); }
    private static int central(byte[] bytes) { return le(bytes).getInt(bytes.length - 6); }

    private static void mutateHeader(byte[] archive, int local, int central, int value, boolean replace) {
        ByteBuffer buffer = le(archive);
        if (!replace) { value |= Short.toUnsignedInt(buffer.getShort(local)); }
        buffer.putShort(local, (short) value);
        buffer.putShort(central(archive) + central, (short) value);
    }

    private static void replaceArchiveName(byte[] archive, String old, String replacement) {
        replaceArchiveName(archive, old, replacement, 2);
    }

    private static void replaceArchiveName(byte[] archive, String old, String replacement, int pairCount) {
        byte[] from = bytes(old);
        byte[] to = bytes(replacement);
        int locals = 0;
        int centrals = 0;
        int central = central(archive);
        for (int i = 0; i + from.length <= archive.length; i++) {
            if (Arrays.equals(archive, i, i + from.length, from, 0, from.length)) {
                if (i < central && locals < pairCount) {
                    System.arraycopy(to, 0, archive, i, to.length);
                    locals++;
                } else if (i >= central && centrals < pairCount) {
                    System.arraycopy(to, 0, archive, i, to.length);
                    centrals++;
                }
            }
        }
        check(locals > 0 && locals == centrals, "Did not change both ZIP name records");
    }

    private static int xmlEvents(Map<String, byte[]> parts) throws Exception {
        var factory = XMLInputFactory.newDefaultFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        int count = 0;
        for (var part : parts.entrySet()) {
            if (part.getKey().endsWith(".xml") || part.getKey().endsWith(".rels")) {
                var xml = factory.createXMLStreamReader(new ByteArrayInputStream(part.getValue()));
                try {
                    count++; // START_DOCUMENT
                    while (xml.hasNext()) { xml.next(); count++; }
                } finally { xml.close(); }
            }
        }
        return count;
    }

    private static List<String> names(Path temp) throws IOException {
        try (var paths = Files.list(temp)) {
            return paths.map(path -> path.getFileName().toString()).sorted().toList();
        }
    }

    private static void measure(String fixture) throws Exception {
        String table = table(row(cell(p("Room")), cell(p("Course")), cell(p("Time"))),
                row(cell(p("301")), cell(p("Algorithms")), cell(p("Noon"))));
        Map<String, byte[]> documents = new LinkedHashMap<>();
        documents.put("small", zip(fixture(p("The fictional IIT notice") + p("The study group meets today.")).parts));
        documents.put("table-heavy", zip(fixture(table.repeat(100)).parts));
        documents.put("Bangla", zip(fixture(p("বাংলা একাডেমিক নোটিশ 😀") + p("অনুশীলন ও আলোচনা")).parts));
        documents.put("near-text-limit", zip(fixture(p(letters(199_995) + "😀 ")).parts));
        check(documents.containsKey(fixture), "Unknown measurement fixture");
        documents.keySet().retainAll(Set.of(fixture));
        for (var entry : documents.entrySet()) {
            var parts = new LinkedHashMap<String, byte[]>();
            try (var zip = new ZipInputStream(new ByteArrayInputStream(entry.getValue()))) {
                for (ZipEntry part; (part = zip.getNextEntry()) != null;) {
                    parts.put(part.getName(), zip.readAllBytes());
                }
            }
            List<Integer> sizes = parts.values().stream().map(a -> a.length).toList();
            System.out.printf("METRICS %s bytes=%d entries=%d inflated=%s actualTotal=%d XML-events=%d%n",
                    entry.getKey(), entry.getValue().length, sizes.size(), sizes,
                    sizes.stream().mapToInt(n -> n).sum(), xmlEvents(parts));
        }
        Path temp = Path.of(System.getProperty("java.io.tmpdir"));
        List<String> before = names(temp);
        for (int trial = 0; trial < 4; trial++) {
            for (var entry : documents.entrySet()) {
                long heapBefore = usedHeap();
                long start = System.nanoTime();
                String text = extract(entry.getValue());
                long elapsed = System.nanoTime() - start;
                long heapAfter = usedHeap();
                System.out.printf("TRIAL %d %s ms=%.1f heapBefore=%d heapAfter=%d text=%d tokens=%d%n",
                        trial, entry.getKey(), elapsed / 1e6, heapBefore, heapAfter, text.length(),
                        new TextProcessor().tokenize(text).size());
            }
        }
        equal(before, names(temp));
        System.out.println("Measurement fixture directory clean");
    }

    private static long usedHeap() {
        Runtime runtime = Runtime.getRuntime();
        return runtime.totalMemory() - runtime.freeMemory();
    }
}
