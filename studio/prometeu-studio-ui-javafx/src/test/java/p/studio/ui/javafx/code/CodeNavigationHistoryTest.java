package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import p.studio.api.project.SourceRevision;
import p.studio.api.session.ProjectDocuments;

class CodeNavigationHistoryTest {
    @Test
    void preservesIdentityAcrossReopeningButRejectsEditsAndReplacement() {
        var binding = UUID.randomUUID();
        var version = Optional.of(new SourceRevision(UUID.randomUUID(), 1));
        var saved = document(binding, 1, false);
        assertTrue(CodeNavigationHistory.accepts(saved, saved, version, version));
        assertTrue(CodeNavigationHistory.accepts(saved, null, version, version));
        assertTrue(
                CodeNavigationHistory.accepts(
                        saved, document(UUID.randomUUID(), 1, false), version, version));
        assertFalse(
                CodeNavigationHistory.accepts(
                        saved, document(binding, 2, false), version, version));
        assertFalse(
                CodeNavigationHistory.accepts(
                        saved,
                        null,
                        version,
                        Optional.of(new SourceRevision(UUID.randomUUID(), 1))));
        assertFalse(
                CodeNavigationHistory.accepts(document(binding, 1, true), null, version, version));
        assertFalse(
                CodeNavigationHistory.accepts(
                        saved, document(UUID.randomUUID(), 1, true), version, version));
        assertFalse(CodeNavigationHistory.accepts(null, null, version, version));
    }

    private static ProjectDocuments.Document document(UUID binding, int revision, boolean dirty) {
        return new ProjectDocuments.Document(
                "a", "a.pbs", "pbs", binding, revision, "text", dirty, true);
    }
}
