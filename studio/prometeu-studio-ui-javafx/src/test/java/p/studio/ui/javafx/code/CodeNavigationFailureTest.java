package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.Test;
import p.studio.api.session.ProjectLanguageService.DefinitionStatus;

class CodeNavigationFailureTest {
    @Test
    void distinguishesAnalysisFailureCancellationAndMissingResult() {
        assertEquals(
                DefinitionStatus.FAILED, CodeNavigation.failureStatus(new IllegalStateException()));
        assertEquals(
                DefinitionStatus.FAILED,
                CodeNavigation.failureStatus(new CompletionException(new IllegalStateException())));
        assertEquals(
                DefinitionStatus.STALE,
                CodeNavigation.failureStatus(new CompletionException(new CancellationException())));
        assertEquals(DefinitionStatus.UNAVAILABLE, CodeNavigation.failureStatus(null));
    }
}
