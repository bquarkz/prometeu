package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import p.studio.api.session.SemanticRenameCandidate;
import p.studio.api.session.SemanticRenameStatus;

class ProjectSemanticRenameServiceTest {
    @Test
    void rejectsCandidateFromOutsideSession() {
        var service = new ProjectSemanticRenameService(null, null, id -> Optional.empty());
        var foreign =
                new SemanticRenameCandidate() {
                    public String label() {
                        return "foreign";
                    }

                    public String placeholder() {
                        return "name";
                    }
                };
        assertEquals(
                SemanticRenameStatus.STALE,
                service.analyze(foreign, "newName", () -> false).status());
    }

    @Test
    void cancellationStopsBeforeCapturing() {
        var service = new ProjectSemanticRenameService(null, null, id -> Optional.empty());
        assertEquals(
                SemanticRenameStatus.CANCELLED, service.identify(null, null, () -> true).status());
    }
}
