package p.infra.process;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class ProcessExecutorTest {
    private ProcessExecutor.Request command(String script, Duration timeout, int limit) {
        return new ProcessExecutor.Request(
                Path.of("/bin/sh"), List.of("-c", script), null, Map.of(), timeout, limit);
    }

    @Test
    void drainsBothStreamsAndBoundsOutput() throws Exception {
        var result =
                ProcessExecutor.execute(
                        command(
                                "i=0; while [ $i -lt 10000 ]; do echo abcdefgh; echo ijklmnop >&2; i=$((i+1)); done",
                                Duration.ofSeconds(10),
                                100));
        assertEquals(0, result.exitCode());
        assertEquals(100, result.stdout().bytes().length);
        assertEquals(100, result.stderr().bytes().length);
        assertTrue(result.stdout().truncated());
        assertTrue(result.stderr().truncated());
    }

    @Test
    void timesOutAndClosesStdin() throws Exception {
        var eof =
                ProcessExecutor.execute(
                        command("read x || echo closed", Duration.ofSeconds(2), 100));
        assertEquals("closed", eof.stdout().text().strip());
        long start = System.nanoTime();
        assertThrows(
                IOException.class,
                () -> ProcessExecutor.execute(command("sleep 10", Duration.ofMillis(100), 100)));
        assertTrue(Duration.ofNanos(System.nanoTime() - start).toSeconds() < 4);
    }

    @Test
    void inheritedPipeDoesNotBlockCaller() {
        long start = System.nanoTime();
        assertThrows(
                IOException.class,
                () ->
                        ProcessExecutor.execute(
                                command("sleep 5 & exit 0", Duration.ofSeconds(2), 100)));
        assertTrue(Duration.ofNanos(System.nanoTime() - start).toSeconds() < 4);
    }

    @Test
    void passesArgumentsDirectoryEnvironmentAndExitStatus() throws Exception {
        var cwd = Files.createTempDirectory("process-test-");
        try {
            var request =
                    new ProcessExecutor.Request(
                            Path.of("/bin/sh"),
                            List.of(
                                    "-c",
                                    "printf '%s|%s|%s' \"$1\" \"$PWD\" \"$EXAMPLE_VALUE\"; printf error >&2; exit 7",
                                    "fixture",
                                    "literal $(ignored)"),
                            cwd,
                            Map.of("EXAMPLE_VALUE", "value with spaces"),
                            Duration.ofSeconds(2),
                            1024);
            var result = ProcessExecutor.execute(request);
            assertEquals(7, result.exitCode());
            assertEquals(
                    "literal $(ignored)|" + cwd.toRealPath() + "|value with spaces",
                    result.stdout().text());
            assertEquals("error", result.stderr().text());
        } finally {
            Files.delete(cwd);
        }
    }

    @Test
    void rejectsInvalidExecutableAndLaunchFailure() {
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new ProcessExecutor.Request(
                                Path.of("relative"),
                                List.of(),
                                null,
                                Map.of(),
                                Duration.ofSeconds(1),
                                1));
        assertThrows(
                IOException.class,
                () ->
                        ProcessExecutor.execute(
                                new ProcessExecutor.Request(
                                        Path.of("/does-not-exist"),
                                        List.of(),
                                        null,
                                        Map.of(),
                                        Duration.ofSeconds(1),
                                        1)));
    }

    @Test
    void preservesInterruptAndReturnsPromptly() throws Exception {
        var started = new CountDownLatch(1);
        var interrupted = new AtomicBoolean();
        var worker =
                Thread.ofPlatform()
                        .start(() -> {
                            started.countDown();
                            try {
                                ProcessExecutor.execute(
                                        command("sleep 10", Duration.ofSeconds(20), 100));
                            } catch (InterruptedException expected) {
                                interrupted.set(Thread.currentThread().isInterrupted());
                            } catch (IOException failure) {
                                throw new AssertionError(failure);
                            }
                        });
        assertTrue(started.await(1, TimeUnit.SECONDS));
        Thread.sleep(100);
        worker.interrupt();
        worker.join(3000);
        assertFalse(worker.isAlive());
        assertTrue(interrupted.get());
    }

    @Test
    void invocationsAreIndependent() throws Exception {
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a =
                    pool.submit(() ->
                            ProcessExecutor.execute(
                                            command("printf first", Duration.ofSeconds(2), 100))
                                    .stdout()
                                    .text());
            var b =
                    pool.submit(() ->
                            ProcessExecutor.execute(
                                            command("printf second", Duration.ofSeconds(2), 100))
                                    .stdout()
                                    .text());
            assertEquals("first", a.get());
            assertEquals("second", b.get());
        }
    }

    @Test
    void preInterruptedCallerDoesNotLaunch() throws Exception {
        var marker = Files.createTempFile("process-marker-", ".txt");
        Files.delete(marker);
        try {
            Thread.currentThread().interrupt();
            assertThrows(
                    InterruptedException.class,
                    () ->
                            ProcessExecutor.execute(
                                    command("touch '" + marker + "'", Duration.ofSeconds(2), 100)));
            assertTrue(Thread.currentThread().isInterrupted());
            assertFalse(Files.exists(marker));
        } finally {
            Thread.interrupted();
            Files.deleteIfExists(marker);
        }
    }
}
