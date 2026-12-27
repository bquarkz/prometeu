package p.vfs.impl;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.vfs.api.VfsEntryKind;
import p.vfs.api.VfsStatus;

class LocalVfsTest {
    @TempDir Path root;

    @Test
    void exclusionAppliesToDescendantsEvenWhenOnlyTheirParentMatches() throws Exception {
        var excluded = Path.of("private");
        var hiddenFile = Files.createDirectories(root.resolve(excluded)).resolve("state.txt");
        Files.writeString(hiddenFile, "state");
        var included = Path.of("private-other", "source.txt");
        Files.createDirectories(root.resolve(included.getParent()));
        Files.writeString(root.resolve(included), "source");
        try (var vfs =
                LocalVfs.open(root, LocalVfsOptions.defaults().excluding(excluded::equals))) {
            assertFalse(vfs.snapshot().entries().containsKey(excluded));
            assertFalse(vfs.snapshot().entries().containsKey(root.relativize(hiddenFile)));
            assertThrows(
                    IllegalArgumentException.class, () -> vfs.read(root.relativize(hiddenFile)));
            assertTrue(vfs.snapshot().entries().containsKey(included));
            assertEquals("state", Files.readString(hiddenFile));
        }
    }

    @Test
    void detectsLossAndReconcilesWithoutReportingUnreadableTreeAsDeletion() throws Exception {
        Path file = root.resolve("a.bin");
        Files.write(file, new byte[] {0, 1, -1});
        try (var vfs = LocalVfs.open(root)) {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (vfs.snapshot().degraded() && System.nanoTime() < deadline) Thread.sleep(10);
            var before = vfs.refresh();
            vfs.markObservationLoss("simulated overflow");
            assertTrue(vfs.snapshot().degraded());
            var degraded = vfs.refresh();
            assertTrue(degraded.degraded());
            assertTrue(degraded.healthRevision() > before.healthRevision());
            assertEquals(
                    before.entries().get(Path.of("a.bin")).revision(),
                    degraded.entries().get(Path.of("a.bin")).revision());
            vfs.markWatcherReady();
            var recovered = vfs.refresh();
            assertFalse(recovered.degraded());
            assertTrue(recovered.healthRevision() > degraded.healthRevision());
            assertArrayEquals(new byte[] {0, 1, -1}, vfs.read(Path.of("a.bin")));
        }
    }

    @Test
    void retriesUnavailableWatcherAndReconcilesWhileDegraded() throws Exception {
        Files.writeString(root.resolve("a"), "before");
        var attempts = new AtomicInteger();
        var retry = new CountDownLatch(1);
        var firstAttempt = new CountDownLatch(1);
        var fail = new CountDownLatch(1);
        var options = new LocalVfsOptions(1024, 50, 1000);
        try (var vfs =
                LocalVfs.open(
                        root,
                        options,
                        () -> {
                            if (attempts.getAndIncrement() == 0) {
                                firstAttempt.countDown();
                                try {
                                    if (!fail.await(5, TimeUnit.SECONDS))
                                        throw new IOException("failure signal timed out");
                                } catch (InterruptedException interrupted) {
                                    Thread.currentThread().interrupt();
                                    throw new IOException(interrupted);
                                }
                                throw new IOException("simulated watcher failure");
                            }
                            try {
                                if (!retry.await(5, TimeUnit.SECONDS))
                                    throw new IOException("retry timed out");
                            } catch (InterruptedException interrupted) {
                                Thread.currentThread().interrupt();
                                throw new IOException(interrupted);
                            }
                            return root.getFileSystem().newWatchService();
                        })) {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            assertTrue(firstAttempt.await(5, TimeUnit.SECONDS));
            long previousRevision = vfs.snapshot().entries().get(Path.of("a")).revision();
            Files.writeString(root.resolve("a"), "after");
            fail.countDown();
            while (vfs.snapshot().entries().get(Path.of("a")).revision() == previousRevision
                    && System.nanoTime() < deadline) Thread.sleep(10);
            assertNotEquals(
                    previousRevision, vfs.snapshot().entries().get(Path.of("a")).revision());
            assertTrue(vfs.snapshot().degraded());
            assertArrayEquals("after".getBytes(), vfs.read(Path.of("a")));
            retry.countDown();
            while (vfs.snapshot().degraded() && System.nanoTime() < deadline) Thread.sleep(10);
            assertFalse(vfs.snapshot().degraded());
            assertTrue(attempts.get() >= 2);
        } finally {
            fail.countDown();
            retry.countDown();
        }
    }

    @Test
    void boundedCacheEvictsLeastRecentlyUsedAndDoesNotRetainOversizeContent() throws Exception {
        Files.writeString(root.resolve("a"), "aa");
        Files.writeString(root.resolve("b"), "bb");
        Files.writeString(root.resolve("c"), "cc");
        Files.writeString(root.resolve("large"), "12345");
        try (var vfs = LocalVfs.open(root, new LocalVfsOptions(4, 50, 60000))) {
            var bytes = vfs.read(Path.of("a"));
            vfs.read(Path.of("b"));
            bytes[0] = 0;
            assertArrayEquals("aa".getBytes(), vfs.read(Path.of("a")));
            vfs.read(Path.of("c"));
            assertTrue(cache(vfs).containsKey(Path.of("a")));
            assertFalse(cache(vfs).containsKey(Path.of("b")));
            assertTrue(cache(vfs).containsKey(Path.of("c")));
            vfs.read(Path.of("large"));
            assertFalse(cache(vfs).containsKey(Path.of("large")));
            assertEquals(4, cache(vfs).values().stream().mapToInt(value -> value.length).sum());
        }
    }

    @Test
    void partialWatcherEventsDoNotPostponeSafetyDeadline() {
        long deadline = TimeUnit.SECONDS.toNanos(60);
        for (long second = 1; second < 60; second++) {
            assertEquals(
                    deadline,
                    LocalVfsWatcher.nextSafetyDeadline(
                            deadline, TimeUnit.SECONDS.toNanos(second), false, 60000));
        }
        assertEquals(TimeUnit.SECONDS.toNanos(60), deadline);
        assertEquals(
                TimeUnit.SECONDS.toNanos(120),
                LocalVfsWatcher.nextSafetyDeadline(deadline, deadline, true, 60000));
    }

    @Test
    void createsDirectoriesExclusivelyAndPublishesThem() throws Exception {
        try (var vfs = LocalVfs.open(root)) {
            var created = vfs.createDirectory(Path.of("assets"));
            assertEquals(VfsStatus.APPLIED, created.status());
            assertEquals(
                    VfsEntryKind.DIRECTORY,
                    created.snapshot().entries().get(Path.of("assets")).kind());
            assertEquals(VfsStatus.ALREADY_EXISTS, vfs.createDirectory(Path.of("assets")).status());
            assertTrue(Files.isDirectory(root.resolve("assets")));
        }
    }

    @Test
    void subscribersAreIsolatedAndMayReenter() throws Exception {
        Files.writeString(root.resolve("a"), "a");
        try (var vfs = LocalVfs.open(root)) {
            CountDownLatch delivered = new CountDownLatch(1);
            vfs.observe(_ -> {
                throw new AssertionError("subscriber failure");
            });
            var observation =
                    vfs.observe(_ -> {
                        vfs.snapshot();
                        delivered.countDown();
                    });
            Files.writeString(root.resolve("a"), "b");
            vfs.refresh();
            assertTrue(delivered.await(5, TimeUnit.SECONDS));
            observation.subscription().close();
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<Path, byte[]> cache(LocalVfs vfs) throws Exception {
        var field = LocalVfs.class.getDeclaredField("cache");
        field.setAccessible(true);
        synchronized (vfs) {
            return new HashMap<>((Map<Path, byte[]>) field.get(vfs));
        }
    }
}
