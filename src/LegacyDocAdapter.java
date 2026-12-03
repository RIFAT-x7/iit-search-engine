import edu.du.iit.spl1.docworker.protocol.Frame;
import java.io.IOException;
import java.nio.file.Path;

final class LegacyDocAdapter implements AutoCloseable {
    private static final int MAX_TOKEN_POSITIONS = 50_000;
    private final DocWorkerBundle bundle;
    private final DocWorkerSupervisor supervisor;

    LegacyDocAdapter(Path install, Path staging, Path java, long javaSize, String javaHash, String manifestHash)
            throws DocumentExtractionException {
        try {
            bundle = new DocWorkerBundle(install, java, javaSize, javaHash, manifestHash);
            if (staging == null || staging.startsWith(install) || install.startsWith(staging)) {
                throw new IOException("Overlapping installation and staging");
            }
            supervisor = new DocWorkerSupervisor(bundle.java(), staging);
        } catch (IOException | RuntimeException e) {
            throw new DocumentExtractionException(DocumentExtractionException.Reason.DOC_PARSER_FAILURE);
        }
    }

    LegacyDocAdapter(DocWorkerBundle bundle, DocWorkerSupervisor supervisor) {
        this.bundle = bundle;
        this.supervisor = supervisor;
    }

    String extract(byte[] originalBytes) throws DocumentExtractionException {
        if (originalBytes == null || originalBytes.length == 0) {
            throw new DocumentExtractionException(DocumentExtractionException.Reason.INVALID_DOC);
        }
        if (originalBytes.length > Frame.MAX_INPUT) {
            throw new DocumentExtractionException(DocumentExtractionException.Reason.DOC_INPUT_LIMIT);
        }
        Frame.Result result = supervisor.invoke(originalBytes, bundle.child(), DocWorkerSupervisor.DEADLINE, bundle).result();
        if (result.status() != Frame.Status.OK) {
            throw new DocumentExtractionException(switch (result.status()) {
                case INPUT_LIMIT -> DocumentExtractionException.Reason.DOC_INPUT_LIMIT;
                case INVALID_INPUT -> DocumentExtractionException.Reason.INVALID_DOC;
                case OUTPUT_LIMIT -> DocumentExtractionException.Reason.DOC_TEXT_LIMIT;
                default -> DocumentExtractionException.Reason.DOC_PARSER_FAILURE;
            });
        }
        String text = result.text();
        if (new TextProcessor().tokenize(text).size() > MAX_TOKEN_POSITIONS) {
            throw new DocumentExtractionException(DocumentExtractionException.Reason.DOC_TOKEN_LIMIT);
        }
        return text;
    }

    @Override
    public void close() throws DocumentExtractionException {
        try {
            supervisor.close();
        } catch (IOException e) {
            throw new DocumentExtractionException(DocumentExtractionException.Reason.DOC_PARSER_FAILURE);
        }
    }
}
