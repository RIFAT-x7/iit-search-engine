import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** Bounded pipes for an owned process. Callers supply file or closed stdin. */
final class OcrProcess {
    record Result(int exit, byte[] stdout, byte[] stderr) { }

    static Result read(Process process, int seconds, int stdoutLimit) throws IOException {
        var stdout = new FutureTask<>(() -> bounded(process.getInputStream(), stdoutLimit));
        var stderr = new FutureTask<>(() -> bounded(process.getErrorStream(), 16_384));
        Thread out = Thread.startVirtualThread(stdout);
        Thread err = Thread.startVirtualThread(stderr);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        try {
            while (!process.waitFor(25, TimeUnit.MILLISECONDS)) {
                if (stdout.isDone()) { stdout.get(); }
                if (stderr.isDone()) { stderr.get(); }
                if (System.nanoTime() >= deadline) { throw OcrWorker.error("OCR_TIMEOUT"); }
            }
            long remaining = Math.max(1, deadline - System.nanoTime());
            return new Result(process.exitValue(), stdout.get(remaining, TimeUnit.NANOSECONDS),
                    stderr.get(Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw OcrWorker.error("OCR_FAILED");
        } catch (java.util.concurrent.TimeoutException timeout) {
            throw OcrWorker.error("OCR_TIMEOUT");
        } catch (ExecutionException brokenPipe) {
            if (brokenPipe.getCause() instanceof DocumentExtractionException rejection) { throw rejection; }
            throw OcrWorker.error("OCR_FAILED");
        } finally {
            if (process.isAlive()) { stop(process); }
            out.interrupt();
            err.interrupt();
        }
    }

    static void stop(Process process) {
        // Stop the worker first so it cannot launch another page. Retain handles
        // to its current descendants, including the native recognizer.
        var descendants = process.descendants().toList();
        process.destroyForcibly();
        descendants.forEach(ProcessHandle::destroyForcibly);
        boolean interrupted = Thread.interrupted();
        try {
            process.waitFor(2, TimeUnit.SECONDS);
            for (ProcessHandle child : descendants) {
                if (child.isAlive()) { child.onExit().get(2, TimeUnit.SECONDS); }
            }
        } catch (InterruptedException cancelled) {
            interrupted = true;
        } catch (ExecutionException | java.util.concurrent.TimeoutException ignored) {
            // Termination was requested for every captured process handle.
        } finally {
            if (interrupted) { Thread.currentThread().interrupt(); }
        }
    }

    private static byte[] bounded(InputStream pipe, int max) throws IOException {
        try (pipe) {
            byte[] data = pipe.readNBytes(max + 1);
            if (data.length > max) { throw OcrWorker.error("OCR_LIMIT"); }
            return data;
        }
    }
}
