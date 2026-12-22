package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class CodeReferenceLifecycleTest {
    @Test
    void lateWorkerResultCannotPublishAfterCancellation() throws Exception {
        var lifecycle = new CodeReferenceLifecycle();
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var result =
                CompletableFuture.supplyAsync(() -> {
                    started.countDown();
                    await(release);
                    return lifecycle.current(true, true, true, true);
                });
        try {
            await(started);
            lifecycle.cancel();
        } finally {
            release.countDown();
        }
        assertFalse(result(result));
    }

    @Test
    void staleSnapshotCannotPublishAfterWorkerIsReleased() throws Exception {
        var lifecycle = new CodeReferenceLifecycle();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var valid = new AtomicBoolean(true);
        var result =
                CompletableFuture.supplyAsync(() -> {
                    entered.countDown();
                    await(release);
                    return lifecycle.current(true, true, true, valid.get());
                });
        try {
            await(entered);
            valid.set(false);
        } finally {
            release.countDown();
        }
        assertFalse(result(result));
    }

    private static boolean result(CompletableFuture<Boolean> future) throws Exception {
        try {
            return future.get(5, TimeUnit.SECONDS);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw failure;
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS), "Timed out waiting for test barrier");
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError(failure);
        }
    }

    @Test
    void publicationRequiresTheSameRequestControlVisibilityAndSnapshot() {
        var lifecycle = new CodeReferenceLifecycle();
        assertTrue(lifecycle.current(true, true, true, true));
        assertFalse(lifecycle.current(false, true, true, true));
        assertFalse(lifecycle.current(true, false, true, true));
        assertFalse(lifecycle.current(true, true, false, true));
        assertFalse(lifecycle.current(true, true, true, false));
        lifecycle.cancel();
        assertFalse(lifecycle.current(true, true, true, true));
    }
}
