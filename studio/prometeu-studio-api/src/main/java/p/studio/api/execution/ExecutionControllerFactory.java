package p.studio.api.execution;

import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.project.ProjectReference;

public interface ExecutionControllerFactory {
    ExecutionController create(
            ProjectReference project, ProjectLocalStudioSetup setup, ExecutionSession session);

    default ExecutionController create(
            ProjectReference project,
            ProjectLocalStudioSetup setup,
            ExecutionSession session,
            PlayOptions options) {
        if (options.disposableSave() || options.debug())
            throw new UnsupportedOperationException("Requested Play mode unavailable");
        return create(project, setup, session);
    }
}
