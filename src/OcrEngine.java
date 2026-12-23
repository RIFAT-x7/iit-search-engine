import java.awt.image.BufferedImage;
import java.io.IOException;

@FunctionalInterface
interface OcrEngine {
    String recognize(BufferedImage image) throws IOException;
}
