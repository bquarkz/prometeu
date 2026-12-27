package p.studio.language.internal;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import p.studio.compiler.services.FrontendCompletionProvider;
import p.studio.compiler.services.FrontendCompletionRequest;
import p.studio.compiler.services.FrontendCompletionResult;
import p.studio.compiler.services.FrontendCompletionStatus;
import p.studio.language.api.*;

class FrontendCompletionLanguageTest {
    @Test
    void forwardsLanguageTriggersAsAnImmutableSnapshot() {
        var triggers = new HashSet<>(Set.of(":", "😀"));
        var provider =
                new FrontendCompletionProvider() {
                    @Override
                    public Set<String> triggerCharacters() {
                        return triggers;
                    }

                    @Override
                    public boolean triggersAutomatically(int codePoint) {
                        return codePoint == ' ';
                    }

                    @Override
                    public FrontendCompletionResult complete(
                            FrontendCompletionRequest request, BooleanSupplier cancelled) {
                        return new FrontendCompletionResult(
                                FrontendCompletionStatus.COMPLETE, 0, 0, List.of());
                    }
                };
        var language = new FrontendCompletionLanguage(provider);
        var declared = language.triggerCharacters();
        triggers.clear();
        assertEquals(Set.of(":", "😀"), declared);
        assertThrows(UnsupportedOperationException.class, () -> declared.add("."));
        assertTrue(language.triggersAutomatically(' '));
        assertFalse(language.triggersAutomatically('a'));
    }

    @Test
    void delegatesRemainFunctionalInterfacesWithoutAdditionalTriggers() {
        CompletionLanguage language =
                (request, cancelled) ->
                        new CompletionResult(CompletionStatus.COMPLETE, 0, 0, List.of());
        var frontend =
                new FrontendCompletionLanguage((request, cancelled) ->
                        new FrontendCompletionResult(
                                FrontendCompletionStatus.COMPLETE, 0, 0, List.of()));
        assertEquals(Set.of(), language.triggerCharacters());
        assertEquals(Set.of(), frontend.triggerCharacters());
        assertFalse(language.triggersAutomatically('a'));
        assertFalse(frontend.triggersAutomatically('a'));
        assertThrows(
                UnsupportedOperationException.class, () -> language.triggerCharacters().add("."));
        assertThrows(
                UnsupportedOperationException.class, () -> frontend.triggerCharacters().add("."));
    }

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
