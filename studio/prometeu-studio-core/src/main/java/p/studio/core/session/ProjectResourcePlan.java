package p.studio.core.session;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import p.studio.api.session.ProjectDocuments;

record ProjectResourcePlan(
        ProjectResourceTransactions owner,
        ProjectDocuments.WorkspaceEdit edit,
        List<ProjectResourceTarget> targets,
        long controlGeneration,
        AtomicBoolean claimed)
        implements ProjectDocuments.WorkspaceEditPreview {
    ProjectResourcePlan {
        targets = List.copyOf(targets);
    }

    @Override
    public List<ProjectDocuments.WorkspaceFileEdit> files() {
        return edit.files();
    }
}
