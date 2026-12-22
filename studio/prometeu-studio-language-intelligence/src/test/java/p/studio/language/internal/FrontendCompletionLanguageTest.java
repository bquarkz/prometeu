package p.studio.language.internal;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;
import p.studio.language.api.*;

class FrontendCompletionLanguageTest {
    private CompletionRequest request() {
        var source =
                new HighlightSource(Path.of("main.pbs"), "", "PROJECT", "main.pbs", "pbs", false);
        return new CompletionRequest(
                new HighlightSnapshot(source, List.of(source), "v1"),
                0,
                0,
                CompletionTrigger.EXPLICIT,
                true);
    }

    @Test
    void convertsFailuresAndCancellationWithoutHidingErrors() {
        var failed =
                new FrontendCompletionLanguage((request, cancelled) -> {
                    throw new IllegalStateException();
                });
        var cancelled =
                new FrontendCompletionLanguage((request, stop) -> {
                    throw new CancellationException();
                });
        var fatal =
                new FrontendCompletionLanguage((request, stop) -> {
                    throw new AssertionError();
                });
        assertEquals(CompletionStatus.FAILED, failed.complete(request(), () -> false).status());
        assertEquals(
                CompletionStatus.CANCELLED, cancelled.complete(request(), () -> false).status());
        assertEquals(CompletionStatus.CANCELLED, failed.complete(request(), () -> true).status());
        assertThrows(AssertionError.class, () -> fatal.complete(request(), () -> false));
    }
}
