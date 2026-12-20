package edu.du.iit.spl1.docworker;

import edu.du.iit.spl1.docworker.protocol.Frame;
import edu.du.iit.spl1.docworker.protocol.BijoyRequest;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import org.apache.poi.hwpf.HWPFDocument;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;

public final class LegacyDocChild {
    public static void main(String[] args) throws IOException {
        byte[] payload = new byte[0];
        Frame.Status status = Frame.Status.OK;
        try {
            BijoyRequest request;
            try { request = BijoyRequest.parse(args); }
            catch (IllegalArgumentException invalid) { throw new DocAdmission.Rejected(Frame.Status.INVALID_OPTIONS); }
            Frame.Result result = extract(request);
            status = result.status();
            payload = Frame.encode(result.text());
            DocAdmission.require(payload.length <= Frame.MAX_PAYLOAD, Frame.Status.OUTPUT_LIMIT,
                    "utf8-payload-limit");
        } catch (DocAdmission.Rejected | IOException | RuntimeException failure) {
            if (cleanupFailed(failure)) {
                status = Frame.Status.CLEANUP_FAILURE;
            } else if (failure instanceof DocAdmission.Rejected rejected) {
                status = rejected.status;
            } else {
                status = Frame.Status.PARSER_FAILURE;
            }
            DocAdmission.log("child-status=" + status + " exception-type=" + failure.getClass().getSimpleName());
            payload = new byte[0];
        }
        try (FileOutputStream stdout = new FileOutputStream(FileDescriptor.out)) {
            Frame.write(stdout, status, payload);
        }
    }

    private static Frame.Result extract(BijoyRequest request) throws IOException, DocAdmission.Rejected {
        try (ParserResources resources = new ParserResources()) {
            long start = System.nanoTime();
            var admitted = CfbAdmissionValidator.inspect(resources.channel);
            byte[] digest = request.mode() == BijoyRequest.Mode.DEFAULT ? null : digest(resources.channel);
            long cfb = System.nanoTime();
            DocAdmission.log("poifs-construction");
            resources.fileSystem = new POIFSFileSystem(resources.channel, true, false);
            DocAdmission.Fib fib = DocAdmission.inspectRoot(resources.fileSystem.getRoot(), admitted);
            System.setProperty("org.apache.poi.hwpf.preserveBinTables", "true");
            System.setProperty("org.apache.poi.hwpf.preserveTextTable", "true");
            DocAdmission.log("hwpf-construction");
            resources.document = new HWPFDocument(resources.fileSystem);
            long opened = System.nanoTime();
            Frame.Result result = digest == null ? new Frame.Result(Frame.Status.OK, DocText.extract(resources.document, fib))
                    : DocText.extract(resources.document, fib, request, digest);
            DocAdmission.log("timing cfbNanos=" + (cfb - start) + " poifsAndHwpfNanos=" + (opened - cfb)
                    + " validationAndRenderNanos=" + (System.nanoTime() - opened));
            return result;
        }
    }

    private static byte[] digest(FileChannel channel) throws IOException, DocAdmission.Rejected {
        var digest = LogicalDoc.sha256();
        var buffer = ByteBuffer.allocate(8192);
        long position = 0;
        long size = channel.size();
        DocAdmission.require(size <= Frame.MAX_INPUT, Frame.Status.INPUT_LIMIT, "input-digest-limit");
        while (position < size) {
            buffer.clear().limit((int) Math.min(buffer.capacity(), size - position));
            int count = channel.read(buffer, position);
            if (count <= 0) { throw new IOException("Incomplete document snapshot"); }
            position += count;
            digest.update(buffer.flip());
        }
        return digest.digest();
    }

    private static boolean cleanupFailed(Throwable failure) {
        if (failure instanceof CleanupProblem) {
            return true;
        }
        for (Throwable suppressed : failure.getSuppressed()) {
            if (cleanupFailed(suppressed)) {
                return true;
            }
        }
        return false;
    }

    private static final class CleanupProblem extends IOException {
        CleanupProblem(Throwable cause) {
            super(cause);
        }
    }

    private static final class ParserResources implements AutoCloseable {
        final FileChannel channel = FileChannel.open(Path.of("input.doc"), StandardOpenOption.READ);
        POIFSFileSystem fileSystem;
        HWPFDocument document;

        ParserResources() throws IOException {}

        @Override
        public void close() throws CleanupProblem {
            try (FileChannel ownedChannel = channel) {
                // Ownership transfers only after HWPF construction returns successfully.
                if (document != null) {
                    document.close();
                } else if (fileSystem != null) {
                    fileSystem.close();
                }
                DocAdmission.require(ownedChannel.isOpen(), "unexpected-channel-ownership");
            } catch (IOException | RuntimeException | DocAdmission.Rejected e) {
                throw new CleanupProblem(e);
            }
            DocAdmission.log("parser-resources=closed");
        }
    }
}
