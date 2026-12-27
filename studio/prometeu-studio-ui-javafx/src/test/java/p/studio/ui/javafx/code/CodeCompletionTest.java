package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import p.studio.language.api.CompletionLanguage;
import p.studio.language.api.CompletionRequest;
import p.studio.language.api.CompletionResult;
import p.studio.language.api.HighlightSnapshot;
import p.studio.language.api.HighlightSource;

class CodeCompletionTest {
    @Test
    void automaticCompletionFollowsTheLanguagePolicy() {
        CompletionLanguage explicitOnly = (request, cancelled) -> null;
        for (String input : List.of("a", "9", "_", "é", "𐐀", ".", " "))
            assertFalse(CodeCompletion.isAutomaticTrigger(input, explicitOnly), input);

        CompletionLanguage otherLanguage =
                new CompletionLanguage() {
                    @Override
                    public Set<String> triggerCharacters() {
                        return Set.of(":", " ", "𐐀");
                    }

                    @Override
                    public CompletionResult complete(
                            CompletionRequest request, BooleanSupplier cancelled) {
                        throw new AssertionError("Only the typing policy is queried");
                    }
                };
        for (String trigger : List.of(":", " ", "𐐀"))
            assertTrue(CodeCompletion.isAutomaticTrigger(trigger, otherLanguage), trigger);
        for (String input : List.of("", "ab", ".", "_", "\uD800"))
            assertFalse(CodeCompletion.isAutomaticTrigger(input, otherLanguage), input);
    }

    @Test
    void aFailingTypingPolicyDoesNotStartCompletion() {
        CompletionLanguage broken =
                new CompletionLanguage() {
                    @Override
                    public boolean triggersAutomatically(int codePoint) {
                        throw new IllegalStateException("Broken typing policy");
                    }

                    @Override
                    public CompletionResult complete(
                            CompletionRequest request, BooleanSupplier cancelled) {
                        throw new AssertionError("Only the typing policy is queried");
                    }
                };
        assertFalse(CodeCompletion.isAutomaticTrigger("a", broken));
    }

    @Test
    void suggestionsShowCallableNamesOnceAndKeepOverloadDetails() {
        var integerSignature = "clamp(value: int) -> int";
        var fixedSignature = "clamp(value: fixed) -> fixed";
        assertEquals(
                "(value: int) -> int", CodeCompletion.suggestionDetail("clamp", integerSignature));
        assertEquals(
                "(value: fixed) -> fixed",
                CodeCompletion.suggestionDetail("clamp", fixedSignature));
        assertEquals(
                integerSignature, CodeCompletion.suggestionDescription("clamp", integerSignature));
        assertEquals(fixedSignature, CodeCompletion.suggestionDescription("clamp", fixedSignature));
        assertEquals("clampTo(limit)", CodeCompletion.suggestionDetail("clamp", "clampTo(limit)"));
        assertEquals("clamp, built-in", CodeCompletion.suggestionDescription("clamp", "built-in"));
        assertEquals("clamp", CodeCompletion.suggestionDescription("clamp", ""));
    }

    @Test
    void provisionalPrefixRequiresUnchangedSurroundingText() {
        assertEquals("fo", CodeCompletion.provisionalPrefix("x f z", 2, 3, "x fo z", 4));
        assertNull(CodeCompletion.provisionalPrefix("x f z", 2, 3, "y fo z", 4));
        assertNull(CodeCompletion.provisionalPrefix("x f z", 2, 3, "x fo q", 4));
        assertNull(CodeCompletion.provisionalPrefix("x f z", 2, 3, "x f😀 z", 4));
    }

    @Test
    void invalidationRevokesAcceptanceWithoutCancelingTypingAndNewIntentRejectsLateResult() {
        var source =
                new HighlightSource(Path.of("main.pbs"), "f", "PROJECT", "main.pbs", "pbs", false);
        var snapshot = new HighlightSnapshot(source, List.of(source), "one");
        var state = new CodeCompletionState();
        long first = state.intent();
        assertTrue(state.publish(first, snapshot));
        state.invalidate();
        assertNull(state.accepted());
        assertEquals(first, state.intent());
        state.nextIntent();
        assertFalse(state.publish(first, snapshot));
        assertNull(state.accepted());
        assertTrue(state.publish(state.intent(), snapshot));
        state.nextIntent();
        assertNull(state.accepted());
    }

    @Test
    void contextNotificationsPreserveIntentAndIgnoreOldOrAlreadyCurrentCaptures() {
        var source =
                new HighlightSource(Path.of("main.pbs"), "f", "PROJECT", "main.pbs", "pbs", false);
        var snapshot = new HighlightSnapshot(source, List.of(source), "one");
        var state = new CodeCompletionState();
        long oldContext = state.replaceContext();
        long currentContext = state.replaceContext();
        state.nextIntent();
        long pendingEdit = state.intent();
        assertFalse(state.contextChanged(oldContext, false));
        assertTrue(state.contextChanged(currentContext, false));
        assertEquals(pendingEdit, state.intent());
        assertTrue(state.publish(pendingEdit, snapshot));
        assertFalse(state.contextChanged(currentContext, true));
        assertSame(snapshot, state.accepted());
        assertFalse(state.contextChanged(oldContext, false));
        assertSame(snapshot, state.accepted());
        assertTrue(state.contextChanged(currentContext, false));
        assertNull(state.accepted());
    }

    @Test
    void waitingConsumesOnlyNewGenerationsAndCancellationClearsIt() {
        var state = new CodeCompletionState();
        state.waitFor(4);
        assertFalse(state.resumeIfChanged(4));
        assertTrue(state.resumeIfChanged(5));
        assertFalse(state.resumeIfChanged(5));
        state.waitFor(5);
        state.nextIntent();
        assertFalse(state.resumeIfChanged(6));
        state.waitFor(6);
        state.stopWaiting();
        assertFalse(state.resumeIfChanged(7));
    }

    @Test
    void waitingDeadlineSurvivesRetriesAndExpiresWithoutPolling() {
        var state = new CodeCompletionState();
        assertEquals(30, state.remainingWait(100, 30));
        state.waitFor(1);
        assertTrue(state.resumeIfChanged(2));
        assertEquals(10, state.remainingWait(120, 30));
        state.waitFor(2);
        assertEquals(0, state.remainingWait(131, 30));
        state.stopWaiting();
        assertEquals(30, state.remainingWait(200, 30));
    }

    @Test
    void expiryRetriesGenerationPublishedBeforeDelayedNotificationOnce() {
        var state = new CodeCompletionState();
        state.waitFor(10);
        assertTrue(state.retryAtExpiry(11));
        assertFalse(state.retryAtExpiry(11));
        state.waitFor(11);
        assertFalse(state.retryAtExpiry(11));
        state.stopWaiting();
        assertFalse(state.retryAtExpiry(12));
    }
}
