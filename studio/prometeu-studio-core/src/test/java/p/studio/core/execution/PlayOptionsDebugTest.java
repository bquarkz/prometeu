package p.studio.core.execution;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import p.studio.api.execution.ExecutionController;
import p.studio.api.execution.ExecutionControllerFactory;
import p.studio.api.execution.ExecutionSession;
import p.studio.api.execution.PlayOptions;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.project.ProjectReference;

final class PlayOptionsDebugTest {
    @Test
    void legacyFactoriesDoNotSilentlyRunARequestedDebugSession() {
        ExecutionControllerFactory legacy =
                new ExecutionControllerFactory() {
                    @Override
                    public ExecutionController create(
                            ProjectReference project,
                            ProjectLocalStudioSetup setup,
                            ExecutionSession session) {
                        return null;
                    }
                };
        assertFalse(new PlayOptions(false).debug());
        assertNull(legacy.create(null, null, null, new PlayOptions(false, false)));
        assertThrows(
                UnsupportedOperationException.class,
                () -> legacy.create(null, null, null, new PlayOptions(false, true)));
    }
}
