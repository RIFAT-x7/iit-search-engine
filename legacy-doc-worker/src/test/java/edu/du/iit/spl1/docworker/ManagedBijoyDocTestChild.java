package edu.du.iit.spl1.docworker;

import edu.du.iit.spl1.docworker.protocol.BijoyRequest;
import edu.du.iit.spl1.docworker.protocol.Frame;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Feeds synthetic font runs to the production renderer inside a supervised child process. */
public final class ManagedBijoyDocTestChild {
    public static void main(String[] args) throws Exception {
        byte[] staged = Files.readAllBytes(Path.of("input.doc"));
        String raw = new String(staged, StandardCharsets.UTF_8);
        int first = raw.indexOf('\r') + 1;
        int second = raw.indexOf('\r', first) + 1;
        var legacy = new LogicalDoc.RunFont("sutonnymj", "sutonnymj");
        var ordinary = new LogicalDoc.RunFont("calibri", "calibri");
        var doc = new LogicalDoc(raw, List.of(
                new LogicalDoc.Run(0, first, 0, legacy),
                new LogicalDoc.Run(first, second, 0, ordinary),
                new LogicalDoc.Run(second, raw.length(), 0, legacy)), List.of(), Map.of(), Set.of());
        var request = BijoyRequest.parse(args);
        var renderer = request.mode() == BijoyRequest.Mode.DEFAULT ? doc.renderer(null) : doc.protocolRenderer();
        renderer.body(first);
        renderer.body(second);
        renderer.body(raw.length());
        Frame.Result result;
        try {
            result = request.mode() == BijoyRequest.Mode.DEFAULT
                    ? new Frame.Result(Frame.Status.OK, renderer.finish())
                    : renderer.finish(request, MessageDigest.getInstance("SHA-256").digest(staged));
        } catch (DocAdmission.Rejected rejected) {
            result = Frame.Result.failed(rejected.status);
        }
        Frame.write(System.out, result.status(), result.text() == null ? new byte[0] : Frame.encode(result.text()));
    }
}
