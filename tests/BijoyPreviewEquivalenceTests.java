import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

final class BijoyPreviewEquivalenceTests {
    public static void main(String[] args) throws Exception {
        byte[] document = Files.readAllBytes(Path.of(args[0]));
        var discovery = DocxBijoySelection.discover(document);
        if (discovery.groups().size() < 2) { throw new AssertionError("Expected multiple genuine groups"); }
        Path root = Files.createTempDirectory("preview-equivalence-").toRealPath();
        try (var store = DocumentStore.openMixed(root); var session = new BijoyAdminSession(store, null)) {
            byte[] synthetic = DocxTextExtractorTests.bijoyPreviewFixture("m‡e©v”P", "Avwg");
            var syntheticDiscovery = DocxBijoySelection.discover(synthetic);
            if (syntheticDiscovery.groups().size() != 2) { throw new AssertionError("Expected split-run groups"); }
            var partial = session.discover("mixed.docx", false, new ByteArrayInputStream(synthetic));
            var partialPreview = session.preview(partial.id(), List.of(0));
            String partialText = BijoyAdminSession.reconstructDocxPreview(synthetic, List.of(0), partialPreview);
            if (!partialText.contains("সর্বোচ্চ") || !partialText.contains("English বাংলা") || !partialText.contains("Avwg")) {
                throw new AssertionError("Contextual conversion or unselected content changed");
            }
            session.commit(partial.id(), List.of(0));
            if (!partialText.equals(store.getSearchEngine().findIndexedContent("mixed.docx").extractedText())) {
                throw new AssertionError("Partial preview differs from committed text");
            }
            for (List<Integer> selected : List.of(List.of(0), java.util.stream.IntStream.range(0, discovery.groups().size()).boxed().toList())) {
                var found = session.discover("original.docx", false, new ByteArrayInputStream(document));
                var preview = session.preview(found.id(), selected);
                var selection = new DocxBijoySelection.Selection(discovery.binding(), DocxBijoySelection.CONVERTER_VERSION, selected);
                String canonical = DocxBijoySelection.extract(document, selection);
                BijoyAdminSession.requirePreviewMatch(canonical,
                        BijoyAdminSession.reconstructDocxPreview(document, selected, preview));
                if (!store.listDocumentNames().equals(List.of("mixed.docx"))) { throw new AssertionError("Preview mutated store"); }
                session.cancel(found.id());
            }
            byte[] unsupported = DocxTextExtractorTests.bijoyManagedFixture("t");
            var found = session.discover("unsupported.docx", false, new ByteArrayInputStream(unsupported));
            try { session.preview(found.id(), List.of(0)); throw new AssertionError("Unsupported conversion accepted"); }
            catch (DocumentExtractionException expected) {
                if (expected.reason() != DocumentExtractionException.Reason.DOCX_CONVERSION_FAILURE) { throw expected; }
            }
            session.cancel(found.id());
            System.out.println("DOCX preview equivalence: 4 checks passed");
        }
    }
}
