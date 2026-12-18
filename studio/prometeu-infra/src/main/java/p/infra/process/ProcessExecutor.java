package p.infra.process;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Executes a finite process while draining both output streams with bounded retention. */
public final class ProcessExecutor {
    private ProcessExecutor() {}

    public record Request(
            Path executable,
            List<String> arguments,
            Path directory,
            Map<String, String> environment,
            Duration timeout,
            int outputLimit) {
        public Request {
            Objects.requireNonNull(executable);
            if (!executable.isAbsolute())
                throw new IllegalArgumentException("Executable must be absolute");
            arguments = List.copyOf(arguments);
            environment = Map.copyOf(environment);
            Objects.requireNonNull(timeout);
            if (timeout.isNegative() || timeout.isZero() || outputLimit < 0)
                throw new IllegalArgumentException("Invalid process limits");
        }
    }

    public record Output(byte[] bytes, boolean truncated) {
        public Output {
            bytes = bytes.clone();
        }

        @Override
        public byte[] bytes() {
            return bytes.clone();
        }

        public String text() {
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    public record Result(int exitCode, Output stdout, Output stderr, Duration duration) {}

    public static Result execute(Request request) throws IOException, InterruptedException {
        if (Thread.currentThread().isInterrupted())
            throw new InterruptedException("Process execution interrupted before launch");
        if (!Files.isRegularFile(request.executable()) || !Files.isExecutable(request.executable()))
            throw new IOException("Executable not found: " + request.executable());
        long start = System.nanoTime();
        var command = new ArrayList<String>();
        command.add(request.executable().toString());
        command.addAll(request.arguments());
        var builder = new ProcessBuilder(command);
        if (request.directory() != null) builder.directory(request.directory().toFile());
        builder.environment().putAll(request.environment());
        Process process = builder.start();
        var out = new Capture(process.getInputStream(), request.outputLimit());
        var err = new Capture(process.getErrorStream(), request.outputLimit());
        Thread stdout = Thread.ofVirtual().start(out);
        Thread stderr = Thread.ofVirtual().start(err);
        try {
            process.getOutputStream().close();
            if (!process.waitFor(request.timeout().toNanos(), TimeUnit.NANOSECONDS))
                throw new IOException("Process timed out: " + request.executable());
            stdout.join(1000);
            stderr.join(1000);
            if (stdout.isAlive() || stderr.isAlive())
                throw new IOException(
                        "Process output streams did not close: " + request.executable());
            if (out.failure.get() != null)
                throw new IOException("Cannot read process stdout", out.failure.get());
            if (err.failure.get() != null)
                throw new IOException("Cannot read process stderr", err.failure.get());
            return new Result(
                    process.exitValue(),
                    out.result(),
                    err.result(),
                    Duration.ofNanos(System.nanoTime() - start));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw interrupted;
        } finally {
            if (process.isAlive()) {
                try {
                    process.descendants().forEach(ProcessHandle::destroyForcibly);
                } catch (RuntimeException unavailable) {
                    /* Process inspection may be unavailable on this host. */
                } finally {
                    process.destroyForcibly();
                }
            }
            // A descendant can retain a pipe after the parent exits. Never let close block the
            // caller.
            Thread.ofVirtual().start(() -> close(process.getInputStream()));
            Thread.ofVirtual().start(() -> close(process.getErrorStream()));
            boolean interrupted = Thread.interrupted();
            try {
                process.waitFor(200, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                interrupted = true;
            }
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private static void close(InputStream stream) {
        try {
            stream.close();
        } catch (IOException ignored) {
        }
    }

    private static final class Capture implements Runnable {
        private final InputStream stream;
        private final int limit;
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private final AtomicReference<IOException> failure = new AtomicReference<>();
        private boolean truncated;

        Capture(InputStream stream, int limit) {
            this.stream = stream;
            this.limit = limit;
        }

        @Override
        public void run() {
            try (stream) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = stream.read(buffer)) != -1) {
                    int retained = Math.min(count, limit - bytes.size());
                    bytes.write(buffer, 0, retained);
                    if (retained < count) truncated = true;
                }
            } catch (IOException e) {
                failure.set(e);
            }
        }

        Output result() {
            return new Output(bytes.toByteArray(), truncated);
        }
    }
}
