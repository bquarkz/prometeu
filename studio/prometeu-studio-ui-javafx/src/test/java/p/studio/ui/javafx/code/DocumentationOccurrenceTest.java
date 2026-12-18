package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.api.session.ProjectLanguageService.DefinitionResult;
import p.studio.api.session.ProjectLanguageService.DefinitionStatus;
import p.studio.api.session.ProjectLanguageService.NavigationIntent;

class DocumentationOccurrenceTest {
    @Test
    void qualifiedNameEndsAtThePointedIdentifier() {
        String source = "Color.rgb(1, 2, 3)";
        assertEquals("Color", CodeLanguagePresentation.qualifiedName(source, 1));
        assertEquals("Color.rgb", CodeLanguagePresentation.qualifiedName(source, 7));
    }

    @Test
    void fallbackOnlyAcceptsUnresolvedDefinitionNotFailuresOrUsages() {
        assertTrue(
                CodeLanguagePresentation.fallbackEligible(
                        new DefinitionResult(DefinitionStatus.NO_RESULT)));
        assertFalse(
                CodeLanguagePresentation.fallbackEligible(
                        new DefinitionResult(
                                DefinitionStatus.NO_RESULT, List.of(), NavigationIntent.USAGES)));
        for (var status :
                List.of(
                        DefinitionStatus.STALE,
                        DefinitionStatus.UNAVAILABLE,
                        DefinitionStatus.UNSUPPORTED,
                        DefinitionStatus.INVALID_POSITION)) {
            var result = new DefinitionResult(status);
            assertFalse(CodeLanguagePresentation.usableDocumentationResult(result));
            assertFalse(CodeLanguagePresentation.fallbackEligible(result));
        }
    }
}
