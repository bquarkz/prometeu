package p.studio.core.project;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/** Read-only metadata inspection for attributes outside Java's POSIX view. */
final class SourceFileMetadata {
    @FunctionalInterface
    interface Probe {
        Observation inspect(Path path, Object key, long inode, BooleanSupplier cancelled)
                throws IOException;
    }

    record Observation(Optional<String> provenance) {}

    private static final String PROVENANCE = "com.apple.provenance";
    private static final int OUTPUT_LIMIT = 8192;
    private static final long TIME_LIMIT = TimeUnit.SECONDS.toNanos(2);
    private static final Pattern FILE =
            Pattern.compile(
                    "^\\s*(\\d+)\\s+-[rwxstST-]{9}([@+]?)[ \\t]+\\d+[ \\t]+\\d+[ \\t]+\\d+[ \\t]+(\\S+)[ \\t]+\\d+[ \\t]+.+$");
    private static final Pattern PROVENANCE_ENTRY =
            Pattern.compile("^\\tcom\\.apple\\.provenance\\t\\s*(\\d+)\\s*$");
    private static final Pattern HEX_BYTES = Pattern.compile("(?:[0-9A-Fa-f]{2}\\s*)+");

    private SourceFileMetadata() {}

    static Probe nativeProbe() {
        if ("Linux".equals(System.getProperty("os.name"))) return LinuxSourceNative::inspect;
        if ("Mac OS X".equals(System.getProperty("os.name")))
            return SourceFileMetadata::inspectDarwin;
        return (path, key, inode, cancelled) -> {
            throw new Unavailable(
                    "Safe editing requires native file metadata inspection on this platform");
        };
    }

    static final class Unavailable extends IOException {
        Unavailable(String message) {
            super(message);
        }
    }

    private static Observation inspectDarwin(
            Path path, Object key, long inode, BooleanSupplier cancelled) throws IOException {
        final var listing =
                command(cancelled, "/bin/ls", "-ldienOb@", "-P", path.toString()).lines().toList();
        if (listing.isEmpty()) throw unsupportedMetadata();
        final var file = FILE.matcher(listing.getFirst());
        if (!file.matches()
                || !file.group(1).equals(Long.toUnsignedString(inode))
                || !file.group(3).equals("-")) {
            throw unsupportedMetadata();
        }
        final var marker = file.group(2);
        if (marker.isEmpty() && listing.size() == 1) return new Observation(Optional.empty());
        if (!marker.equals("@") || listing.size() != 2) throw unsupportedMetadata();
        final var field = PROVENANCE_ENTRY.matcher(listing.get(1));
        if (!field.matches()) throw unsupportedMetadata();

        // The system creates this attribute. A rename may keep it only if the
        // operating system independently assigned the exact same bytes to the stage.
        final var hex =
                command(cancelled, "/usr/bin/xattr", "-spx", PROVENANCE, path.toString()).strip();
        if (!HEX_BYTES.matcher(hex).matches()) throw unsupportedMetadata();
        final var bytes = hex.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
        if (!Integer.toString(bytes.length() / 2).equals(field.group(1)))
            throw unsupportedMetadata();
        return new Observation(Optional.of(bytes));
    }

    private static Unavailable unsupportedMetadata() {
        return new Unavailable(
                "File ACLs, flags or extended attributes cannot be safely preserved");
    }

    private static String command(BooleanSupplier cancelled, String executable, String... arguments)
            throws IOException {
        checkCancelled(cancelled);
        final var argv = new ArrayList<String>(arguments.length + 1);
        argv.add(executable);
        argv.addAll(List.of(arguments));
        final var builder = new ProcessBuilder(argv).redirectErrorStream(true);
        final var environment = builder.environment();
        environment.clear();
        environment.put("LC_ALL", "C");
        environment.put("LANG", "C");
        final Process process;
        try {
            process = builder.start();
        } catch (IOException | SecurityException unavailable) {
            throw new Unavailable("Native file metadata inspection could not start");
        }
        final var output = new CompletableFuture<byte[]>();
        final var reader =
                Thread.ofVirtual()
                        .start(() -> {
                            try (var stream = process.getInputStream()) {
                                final var bytes = stream.readNBytes(OUTPUT_LIMIT + 1);
                                if (bytes.length > OUTPUT_LIMIT)
                                    output.completeExceptionally(unsupportedMetadata());
                                else output.complete(bytes);
                            } catch (IOException failure) {
                                output.completeExceptionally(failure);
                            }
                        });
        final long deadline = System.nanoTime() + TIME_LIMIT;
        try {
            while (!process.waitFor(25, TimeUnit.MILLISECONDS)) {
                checkCancelled(cancelled);
                if (output.isCompletedExceptionally() || System.nanoTime() - deadline >= 0) {
                    throw new Unavailable("Native file metadata inspection exceeded its bounds");
                }
            }
            checkCancelled(cancelled);
            final var bytes =
                    output.get(Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            if (process.exitValue() != 0)
                throw new Unavailable("Native file metadata inspection failed");
            return new String(bytes, StandardCharsets.US_ASCII);
        } catch (ExecutionException | TimeoutException failure) {
            throw new Unavailable("Native file metadata inspection could not read bounded output");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new CancellationException();
        } finally {
            stop(process, reader);
        }
    }

    private static void stop(Process process, Thread reader) {
        if (process.isAlive()) process.destroyForcibly();
        boolean interrupted = Thread.interrupted();
        for (; ; ) {
            try {
                process.waitFor();
                reader.join();
                break;
            } catch (InterruptedException stop) {
                interrupted = true;
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    private static void checkCancelled(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted())
            throw new CancellationException();
    }
}
