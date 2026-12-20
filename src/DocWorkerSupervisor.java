import edu.du.iit.spl1.docworker.protocol.Frame;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestInputStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

final class DocWorkerSupervisor implements AutoCloseable {
    static final Duration DEADLINE = Duration.ofSeconds(15);
    static final Duration CLEANUP = Duration.ofSeconds(3);
    static final int MAX_ACTIVE = 2;
    private static final long POLL = TimeUnit.MILLISECONDS.toNanos(5);
    private static final long GRACE = TimeUnit.MILLISECONDS.toNanos(250);
    private static final List<String> JVM_ENV = List.of("JDK_JAVA_OPTIONS", "JAVA_TOOL_OPTIONS",
            "_JAVA_OPTIONS", "CLASSPATH");

    record Child(String classpath, String mainClass, List<String> args) {
        Child {
            args = List.copyOf(args);
        }
    }

    record Evidence(Frame.Result result, boolean started, boolean exited, Integer exitCode, boolean cleaned,
                    String termination, String overflow, String diagnostics, long stageNanos,
                    long elapsedNanos, int stdoutBytes, int stderrBytes, long pid, int snapshotBytes,
                    String inputHash, String snapshotHash, Exception failure) {}

    // Hooks are package-private test seams. The adapter cannot take a control mode from callers.
    interface Hooks {
        default void at(String point) throws IOException, InterruptedException {}
        default long nanoTime() { return System.nanoTime(); }
        default Process start(ProcessBuilder builder) throws IOException { return builder.start(); }
        default InputStream pipe(InputStream input, boolean stdout) { return input; }
    }

    private final Path java;
    private final Path staging;
    private final Object stagingKey;
    private final Hooks hooks;
    private final Object gate = new Object();
    private final List<Job> retainedFailures = new ArrayList<>(MAX_ACTIVE);
    private volatile boolean closed;
    private volatile boolean poisoned;
    private int active;

    DocWorkerSupervisor(Path java, Path staging) throws IOException {
        this(java, staging, new Hooks() {});
    }

    DocWorkerSupervisor(Path java, Path staging, Hooks hooks) throws IOException {
        this.java = java;
        this.staging = DocWorkerBundle.canonicalDirectory(staging);
        this.stagingKey = identity(staging);
        this.hooks = hooks;
    }

    Evidence invoke(byte[] input, Child child, Duration deadline, DocWorkerBundle verifiedBundle) {
        long started = hooks.nanoTime();
        Job job = new Job();
        if (input == null || input.length == 0 || input.length > Frame.MAX_INPUT) {
            return job.evidence(Frame.Status.INPUT_LIMIT, hooks.nanoTime() - started);
        }
        synchronized (gate) {
            if (closed || poisoned || active >= MAX_ACTIVE || Thread.currentThread().isInterrupted()) {
                return job.evidence(Frame.Status.CHILD_PROCESS_FAILURE, hooks.nanoTime() - started);
            }
            active++;
        }
        long stop = started + deadline.toNanos();
        try {
            try {
                checkActive(stop);
                byte[] snapshot = input.clone();
                hooks.at("before-verification");
                checkActive(stop);
                if (verifiedBundle != null) {
                    verifiedBundle.verify(() -> checkActive(stop));
                }
                hooks.at("before-staging");
                stage(job, snapshot, stop);
                requireOwned(job.directory, job.directoryKey, true);
                checkActive(stop);
                writeLaunchClasspath(job, child.classpath());
            } finally {
                job.stageNanos = hooks.nanoTime() - started;
            }
            job.result = run(job, child, stop);
        } catch (Expired e) {
            job.failure = e;
            job.fail(Frame.Status.TIMEOUT);
        } catch (InterruptedException | InterruptedIOException e) {
            job.failure = e;
            job.interrupted = true;
            job.fail(Frame.Status.CHILD_PROCESS_FAILURE);
        } catch (IOException | RuntimeException e) {
            job.failure = e;
            job.fail(Frame.Status.CHILD_PROCESS_FAILURE);
        } finally {
            try {
                job.interrupted |= Thread.interrupted();
                try {
                    finish(job);
                } catch (RuntimeException e) {
                    job.recordCleanup(e);
                    job.cleaned = false;
                    job.unresolved = true;
                }
                job.interrupted |= Thread.interrupted();
                if (!job.cleaned) {
                    if (job.failure == null && job.result.status() != Frame.Status.OK
                            && job.result.status() != Frame.Status.DISCOVERED) {
                        job.failure = new IOException("Worker result before cleanup: " + job.result.status());
                    }
                    if (job.cleanupFailure != null) {
                        if (job.failure == null) { job.failure = job.cleanupFailure; }
                        else { job.failure.addSuppressed(job.cleanupFailure); }
                    }
                    job.fail(Frame.Status.CLEANUP_FAILURE);
                } else if (job.interrupted || closed) {
                    job.fail(Frame.Status.CHILD_PROCESS_FAILURE);
                }
            } finally {
                synchronized (gate) {
                    if (job.unresolved) {
                        poisoned = true;
                        retainedFailures.add(job);
                    }
                    if (job.result.status() == Frame.Status.OK || job.result.status() == Frame.Status.DISCOVERED) {
                        if (closed || poisoned || Thread.currentThread().isInterrupted()) {
                            job.fail(Frame.Status.CHILD_PROCESS_FAILURE);
                        } else if (stop - hooks.nanoTime() <= 0) {
                            job.failure = new Expired();
                            job.fail(Frame.Status.TIMEOUT);
                        }
                    }
                    active--;
                    gate.notifyAll();
                }
                if (job.interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
        return job.evidence(job.result.status(), hooks.nanoTime() - started);
    }

    private static void writeLaunchClasspath(Job job, String classpath) throws IOException {
        // An ASCII launcher argument avoids Windows' native argv conversion. The standard
        // JAR manifest carries ordered file URLs whose characters are encoded as ASCII.
        String classpathUrls = Pattern.compile(Pattern.quote(File.pathSeparator)).splitAsStream(classpath)
                .map(entry -> Path.of(entry).toUri().toASCIIString())
                .collect(Collectors.joining(" "));
        Manifest manifest = new Manifest();
        Attributes attributes = manifest.getMainAttributes();
        attributes.put(Attributes.Name.MANIFEST_VERSION, "1.0");
        attributes.put(Attributes.Name.CLASS_PATH, classpathUrls);
        Path file = job.directory.resolve("worker-classpath.jar");
        try (OutputStream output = Files.newOutputStream(file, StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            job.launchClasspath = file;
            job.launchClasspathKey = identity(file);
            try (var jar = new JarOutputStream(output, manifest)) {
                // The launch JAR contains only metadata. The verified worker files supply all classes.
            }
        }
    }

    private void stage(Job job, byte[] snapshot, long stop) throws IOException, InterruptedException {
        checkActive(stop);
        job.inputHash = HexFormat.of().formatHex(DocWorkerBundle.digest().digest(snapshot));
        requireOwned(staging, stagingKey, true);
        checkActive(stop);
        job.directory = Files.createTempDirectory(staging, "doc-");
        job.directoryKey = identity(job.directory);
        hooks.at("created-job");
        requireOwned(job.directory, job.directoryKey, true);
        checkActive(stop);
        job.temp = Files.createDirectory(job.directory.resolve("tmp"));
        job.tempKey = identity(job.temp);
        Path file = job.directory.resolve("input.doc");
        checkActive(stop);
        try (OutputStream output = Files.newOutputStream(file, StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            job.file = file;
            job.fileKey = identity(file);
            hooks.at("stage-write");
            checkActive(stop);
            output.write(snapshot);
        }
        checkActive(stop);
        requireOwned(job.file, job.fileKey, false);
        try (DigestInputStream input = new DigestInputStream(
                Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS), DocWorkerBundle.digest())) {
            job.snapshotBytes = input.readNBytes(snapshot.length + 1).length;
            job.snapshotHash = HexFormat.of().formatHex(input.getMessageDigest().digest());
            if (job.snapshotBytes != snapshot.length || Files.size(file) != snapshot.length
                    || !job.inputHash.equals(job.snapshotHash)) {
                throw new IOException("Staging verification failed");
            }
        }
    }

    private Frame.Result run(Job job, Child child, long stop) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of(java.toString(), "-Xms16m", "-Xmx256m", "-XX:-UsePerfData",
                "-Dfile.encoding=UTF-8", "-Djava.io.tmpdir=tmp", "-XX:-CreateCoredumpOnCrash",
                "-XX:ErrorFile=tmp/hs_err_pid%p.log", "-cp", job.launchClasspath.getFileName().toString(),
                child.mainClass()));
        command.addAll(child.args());
        ProcessBuilder builder = new ProcessBuilder(command).directory(job.directory.toFile());
        var env = builder.environment();
        env.keySet().removeIf(key -> JVM_ENV.stream().anyMatch(key::equalsIgnoreCase));
        env.put("TEMP", job.temp.toString());
        env.put("TMP", job.temp.toString());
        env.put("TMPDIR", job.temp.toString());
        hooks.at("before-start");
        checkActive(stop);
        requireOwned(staging, stagingKey, true);
        requireOwned(job.directory, job.directoryKey, true);
        requireOwned(job.temp, job.tempKey, true);
        requireOwned(job.file, job.fileKey, false);
        requireOwned(job.launchClasspath, job.launchClasspathKey, false);
        checkActive(stop);
        job.process = hooks.start(builder); // Retain immediately, before any operation that may fail.
        job.exited = false;
        job.pid = job.process.pid();
        job.out = job.process.getInputStream();
        job.err = job.process.getErrorStream();
        job.in = job.process.getOutputStream();
        hooks.at("registered");
        checkActive(stop);
        job.stdout = new Capture(hooks.pipe(job.out, true), Frame.HEADER_BYTES + Frame.MAX_PAYLOAD, "stdout");
        job.stderr = new Capture(hooks.pipe(job.err, false), Frame.MAX_STDERR, "stderr");
        job.stdout.start();
        hooks.at("first-pipe-started");
        job.stderr.start();
        job.in.close();
        hooks.at("draining");

        while (true) {
            checkActive(stop);
            if (job.stdout.overflow || job.stderr.overflow) {
                return Frame.Result.failed(Frame.Status.OUTPUT_LIMIT);
            }
            if (job.stdout.failed || job.stderr.failed) {
                return Frame.Result.failed(Frame.Status.PROTOCOL_FAILURE);
            }
            if (!job.process.isAlive() && job.stdout.finished() && job.stderr.finished()) {
                // Recheck after observing thread termination to cover an exit/overflow race.
                if (job.stdout.overflow || job.stderr.overflow) {
                    return Frame.Result.failed(Frame.Status.OUTPUT_LIMIT);
                }
                if (job.process.exitValue() != 0) {
                    return Frame.Result.failed(Frame.Status.CHILD_PROCESS_FAILURE);
                }
                if (!job.stdout.eof || !job.stderr.eof) {
                    return Frame.Result.failed(Frame.Status.PROTOCOL_FAILURE);
                }
                Frame.Result decoded = Frame.read(job.stdout.bytes, job.stdout.count);
                checkActive(stop);
                return decoded;
            }
            TimeUnit.NANOSECONDS.sleep(Math.max(1, Math.min(stop - hooks.nanoTime(), POLL)));
        }
    }

    private void checkActive(long stop) throws IOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("DOC request interrupted");
        }
        if (closed || poisoned) {
            throw new IOException("Worker unavailable");
        }
        if (stop - hooks.nanoTime() <= 0) {
            throw new Expired();
        }
    }

    private void finish(Job job) {
        long stop = System.nanoTime() + CLEANUP.toNanos();
        boolean resources = true;
        if (job.process != null) {
            if (job.process.isAlive()) {
                job.termination = "destroy";
                job.process.destroy();
                waitForExit(job, System.nanoTime() + GRACE);
                if (job.process.isAlive()) {
                    job.termination = "destroyForcibly";
                    job.process.destroyForcibly();
                    waitForExit(job, stop);
                }
            }
            job.exited = !job.process.isAlive();
            if (job.exited) {
                job.exitCode = job.process.exitValue();
                join(job, job.stdout, stop);
                join(job, job.stderr, stop);
            }
            resources = close(job, job.in) & close(job, job.out) & close(job, job.err);
            join(job, job.stdout, stop);
            join(job, job.stderr, stop);
            if (!job.exited || !stopped(job.stdout) || !stopped(job.stderr)) {
                job.recordCleanup(new IOException("Worker process or pipe reader still active after cleanup: " + job.pid));
                resources = false;
            }
        }
        boolean paths = true;
        if (job.directory != null) {
            paths = resources && stillOwned(staging, stagingKey, true)
                    && stillOwned(job.directory, job.directoryKey, true);
            if (paths) {
                boolean fileRemoved = remove(job, job.file, job.fileKey, false);
                boolean classpathRemoved = remove(job, job.launchClasspath, job.launchClasspathKey, false);
                boolean tempRemoved = remove(job, job.temp, job.tempKey, true);
                paths = fileRemoved && classpathRemoved && tempRemoved
                        && remove(job, job.directory, job.directoryKey, true);
            } else {
                job.recordCleanup(new IOException("Job directory cleanup refused: " + job.directory));
            }
        }
        job.unresolved = !resources || !paths;
        job.cleaned = resources && paths;
        try {
            hooks.at("cleanup-confirmation");
        } catch (IOException e) {
            job.recordCleanup(e);
            job.cleaned = false;
        } catch (InterruptedException e) {
            job.interrupted = true;
        }
    }

    @Override
    public void close() throws IOException {
        long stop = System.nanoTime() + CLEANUP.toNanos();
        boolean interrupted = false;
        try {
            synchronized (gate) {
                closed = true;
                while (active != 0 && stop - System.nanoTime() > 0) {
                    try {
                        TimeUnit.NANOSECONDS.timedWait(gate, Math.max(1, stop - System.nanoTime()));
                    } catch (InterruptedException e) {
                        interrupted = true;
                    }
                }
                if (active != 0 || !retainedFailures.isEmpty()) {
                    var failure = new IOException("Worker shutdown could not confirm cleanup");
                    for (Job job : retainedFailures) {
                        if (job.failure != null) { failure.addSuppressed(job.failure); }
                    }
                    throw failure;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static Object identity(Path path) throws IOException {
        return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).fileKey();
    }

    private static boolean stillOwned(Path path, Object key, boolean directory) {
        try {
            var attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return (directory ? attributes.isDirectory() : attributes.isRegularFile())
                    && !attributes.isSymbolicLink() && !attributes.isOther()
                    && Objects.equals(key, attributes.fileKey())
                    && path.toRealPath().equals(path);
        } catch (IOException e) {
            return false;
        }
    }

    private static void requireOwned(Path path, Object key, boolean directory) throws IOException {
        if (!stillOwned(path, key, directory)) {
            throw new IOException("DOC staging path changed or is unsafe: " + path);
        }
    }

    private static boolean remove(Job job, Path path, Object key, boolean directory) {
        if (path == null) {
            return true;
        }
        try {
            if (!stillOwned(path, key, directory) || !Files.deleteIfExists(path)) {
                throw new IOException("Staging cleanup could not confirm removal: " + path);
            }
            return true;
        } catch (IOException e) {
            job.recordCleanup(e);
            return false;
        }
    }

    private static boolean close(Job job, AutoCloseable resource) {
        try {
            if (resource != null) {
                resource.close();
            }
            return true;
        } catch (Exception e) {
            job.recordCleanup(e);
            return false;
        }
    }

    private static void waitForExit(Job job, long stop) {
        while (job.process.isAlive() && stop - System.nanoTime() > 0) {
            try {
                job.process.waitFor(Math.max(1, stop - System.nanoTime()), TimeUnit.NANOSECONDS);
            } catch (InterruptedException e) {
                job.interrupted = true;
            }
        }
    }

    private static boolean stopped(Capture capture) {
        return capture == null || capture.finished();
    }

    private static void join(Job job, Capture capture, long stop) {
        while (!stopped(capture) && stop - System.nanoTime() > 0) {
            try {
                TimeUnit.NANOSECONDS.timedJoin(capture.thread, Math.max(1, stop - System.nanoTime()));
            } catch (InterruptedException e) {
                job.interrupted = true;
            }
        }
    }

    private static final class Expired extends IOException {
        Expired() { super("DOC request deadline expired"); }
    }

    private static final class Capture {
        final byte[] bytes;
        final Thread thread;
        volatile int count;
        volatile boolean overflow;
        volatile boolean eof;
        volatile boolean failed;

        Capture(InputStream pipe, int limit, String name) {
            bytes = new byte[limit];
            thread = Thread.ofPlatform().daemon().name("doc-" + name).unstarted(() -> read(pipe));
        }

        void start() { thread.start(); }
        boolean finished() { return !thread.isAlive(); }

        private void read(InputStream pipe) {
            try {
                while (count < bytes.length) {
                    int read = pipe.read(bytes, count, bytes.length - count);
                    if (read < 0) {
                        eof = true;
                        return;
                    }
                    if (read == 0) {
                        throw new IOException("No pipe progress");
                    }
                    count += read;
                }
                overflow = pipe.read() >= 0;
                eof = !overflow;
            } catch (IOException | RuntimeException e) {
                failed = true;
            }
        }
    }

    private static final class Job {
        Process process;
        OutputStream in;
        InputStream out, err;
        Path directory, temp, file, launchClasspath;
        Object directoryKey, tempKey, fileKey, launchClasspathKey;
        Capture stdout, stderr;
        Frame.Result result = Frame.Result.failed(Frame.Status.CHILD_PROCESS_FAILURE);
        boolean exited = true, cleaned = true, interrupted, unresolved;
        String termination = "none";
        Integer exitCode;
        long stageNanos;
        long pid = -1;
        int snapshotBytes;
        String inputHash, snapshotHash;
        Exception failure, cleanupFailure;

        void recordCleanup(Exception cause) {
            if (cleanupFailure == null) { cleanupFailure = new IOException("Worker cleanup failed", cause); }
            else { cleanupFailure.addSuppressed(cause); }
        }

        void fail(Frame.Status status) { result = Frame.Result.failed(status); }

        Evidence evidence(Frame.Status status, long elapsedNanos) {
            boolean outOverflow = stdout != null && stdout.overflow;
            boolean errOverflow = stderr != null && stderr.overflow;
            String overflow = outOverflow ? errOverflow ? "both" : "stdout" : errOverflow ? "stderr" : "";
            int outCount = stdout == null ? 0 : stdout.count;
            int errCount = stderr == null ? 0 : stderr.count;
            return new Evidence(status == result.status() ? result : Frame.Result.failed(status),
                    process != null, exited, exitCode, cleaned, termination, overflow,
                    stderr == null ? "" : new String(stderr.bytes, 0, errCount, StandardCharsets.UTF_8),
                    stageNanos, elapsedNanos, outCount, errCount, pid, snapshotBytes,
                    inputHash, snapshotHash, failure);
        }
    }
}
