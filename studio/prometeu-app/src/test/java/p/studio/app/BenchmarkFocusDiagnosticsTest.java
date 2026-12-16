package p.studio.app;

import java.io.IOException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BenchmarkFocusDiagnosticsTest {
    @Test void cannotQueryUntilInputAlreadyStoppedAndNeverReenablesDispatch() throws Exception {
        var guard = new BenchmarkFocusGuard();
        var called = new AtomicBoolean();
        assertThrows(IllegalStateException.class, () -> BenchmarkFocusDiagnostics.afterStop(guard, "windows", () -> {
            called.set(true); return "app";
        }));
        assertFalse(called.get());
        var editor = new Object();
        guard.arm(editor, true, editor, 1);
        guard.observe(false, editor, 2);
        String result = BenchmarkFocusDiagnostics.afterStop(guard, "ownStage=false", () -> "test-app")
                .get(2, TimeUnit.SECONDS);
        assertTrue(result.contains("lossNs=2"));
        assertTrue(result.contains("queryBeforeNs="));
        assertTrue(result.contains("ownStage=false"));
        assertTrue(result.contains("test-app"));
        assertFalse(guard.canDispatch(true, editor, 3));
    }

    @Test void unavailableProbePreservesStopAndReportsCoverage() throws Exception {
        var guard = new BenchmarkFocusGuard();
        var editor = new Object();
        guard.arm(editor, true, editor, 1);
        guard.observe(true, new Object(), 2);
        String result = BenchmarkFocusDiagnostics.afterStop(guard, "ownStage=true", () -> {
            throw new IOException("unavailable");
        }).get(2, TimeUnit.SECONDS);
        assertTrue(result.contains("unavailable=java.io.IOException"));
        assertFalse(guard.canDispatch(true, editor, 3));
    }
}
