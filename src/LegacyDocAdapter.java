import edu.du.iit.spl1.docworker.protocol.Frame;
import edu.du.iit.spl1.docworker.protocol.BijoyRequest;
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
            throw parserFailure(e);
        }
    }

    LegacyDocAdapter(DocWorkerBundle bundle, DocWorkerSupervisor supervisor) {
        this.bundle = bundle;
        this.supervisor = supervisor;
    }

    String extract(byte[] originalBytes) throws DocumentExtractionException {
        return text(invoke(originalBytes, bundle.child()));
    }

    BijoyRequest.Selection discoverBijoy(byte[] originalBytes) throws DocumentExtractionException {
        Frame.Result result = invoke(originalBytes, conversionChild(BijoyRequest.discover()));
        if (result.status() != Frame.Status.DISCOVERED) { throw failure(result); }
        try { return BijoyRequest.Selection.readDiscovery(result.text()); }
        catch (IllegalArgumentException invalid) {
            throw new DocumentExtractionException(DocumentExtractionException.Reason.DOC_PARSER_FAILURE);
        }
    }

    String extractBijoy(byte[] originalBytes, BijoyRequest.Selection selection) throws DocumentExtractionException {
        BijoyRequest request;
        try { request = BijoyRequest.convert(selection); }
        catch (IllegalArgumentException invalid) {
            throw new DocumentExtractionException(DocumentExtractionException.Reason.DOC_INVALID_CONVERSION_SELECTION);
        }
        return text(invoke(originalBytes, conversionChild(request)));
    }

    private DocWorkerSupervisor.Child conversionChild(BijoyRequest request) throws DocumentExtractionException {
        if (!bundle.supportsBijoy()) {
            throw new DocumentExtractionException(DocumentExtractionException.Reason.DOC_INVALID_CONVERSION_OPTIONS);
        }
        return bundle.child(request);
    }

    private Frame.Result invoke(byte[] originalBytes, DocWorkerSupervisor.Child child) throws DocumentExtractionException {
        if (originalBytes == null || originalBytes.length == 0) {
            throw new DocumentExtractionException(DocumentExtractionException.Reason.INVALID_DOC);
        }
        if (originalBytes.length > Frame.MAX_INPUT) {
            throw new DocumentExtractionException(DocumentExtractionException.Reason.DOC_INPUT_LIMIT);
        }
        var evidence = supervisor.invoke(originalBytes, child, DocWorkerSupervisor.DEADLINE, bundle);
        if (evidence.failure() != null) {
            var failure = failure(evidence.result());
            failure.initCause(evidence.failure());
            throw failure;
        }
        return evidence.result();
    }

    private static DocumentExtractionException failure(Frame.Result result) {
        return new DocumentExtractionException(switch (result.status()) {
            case INPUT_LIMIT -> DocumentExtractionException.Reason.DOC_INPUT_LIMIT;
            case INVALID_INPUT -> DocumentExtractionException.Reason.INVALID_DOC;
            case TIMEOUT -> DocumentExtractionException.Reason.DOC_WORKER_TIMEOUT;
            case CANDIDATE_LIMIT -> DocumentExtractionException.Reason.DOC_CANDIDATE_LIMIT;
            case OUTPUT_LIMIT -> DocumentExtractionException.Reason.DOC_TEXT_LIMIT;
            case INVALID_OPTIONS -> DocumentExtractionException.Reason.DOC_INVALID_CONVERSION_OPTIONS;
            case INVALID_SELECTION -> DocumentExtractionException.Reason.DOC_INVALID_CONVERSION_SELECTION;
            case CONVERSION_FAILURE -> DocumentExtractionException.Reason.DOC_CONVERSION_FAILURE;
            default -> DocumentExtractionException.Reason.DOC_PARSER_FAILURE;
        });
    }

    private static String text(Frame.Result result) throws DocumentExtractionException {
        if (result.status() != Frame.Status.OK) { throw failure(result); }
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
            throw parserFailure(e);
        }
    }

    private static DocumentExtractionException parserFailure(Exception cause) {
        var failure = new DocumentExtractionException(DocumentExtractionException.Reason.DOC_PARSER_FAILURE);
        failure.initCause(cause);
        return failure;
    }
}
