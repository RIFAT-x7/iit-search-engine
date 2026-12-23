import java.io.IOException;
import java.util.List;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.graphics.image.PDImage;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.rendering.PageDrawer;
import org.apache.pdfbox.rendering.PageDrawerParameters;

final class PdfOcr {
    private final OcrEngine engine;

    PdfOcr(OcrEngine engine) { this.engine = engine; }

    void recognize(PDDocument document, List<String> pages, List<Integer> scans) throws IOException {
        if (scans.size() > 3) { throw OcrWorker.error("OCR_LIMIT"); }
        long pixels = 0;
        for (int index : scans) {
            var box = document.getPage(index).getCropBox();
            pixels += OcrWorker.pixels(Math.ceil(box.getWidth() * (OcrWorker.DPI / 72f)),
                    Math.ceil(box.getHeight() * (OcrWorker.DPI / 72f)));
            if (pixels > 12_000_000) { throw OcrWorker.error("OCR_LIMIT"); }
        }
        var renderer = new PDFRenderer(document) {
            private long embeddedPixels;

            @Override
            protected PageDrawer createPageDrawer(PageDrawerParameters parameters) throws IOException {
                return new PageDrawer(parameters) {
                    @Override
                    public void drawImage(PDImage image) throws IOException {
                        charge(image);
                        if (image instanceof org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject x) {
                            var soft = x.getSoftMask();
                            var mask = x.getMask();
                            if (soft != null) { charge(soft); }
                            if (mask != null) { charge(mask); }
                        }
                        super.drawImage(image);
                    }
                };
            }

            private void charge(PDImage image) throws DocumentExtractionException {
                embeddedPixels += OcrWorker.pixels(image.getWidth(), image.getHeight());
                if (embeddedPixels > 18_000_000) { throw OcrWorker.error("OCR_LIMIT"); }
            }
        };
        renderer.setSubsamplingAllowed(true);
        for (int index : scans) {
            var image = renderer.renderImageWithDPI(index, OcrWorker.DPI, ImageType.GRAY);
            try { pages.set(index, OcrWorker.recognize(engine, image)); }
            finally { image.flush(); }
        }
    }
}
