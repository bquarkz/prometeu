package p.studio.api.session;

import java.util.Objects;
import p.studio.api.session.ProjectDocuments.WorkspaceEditPreview;

public record SemanticRenameReview(
        SemanticRenameStatus status, String message, WorkspaceEditPreview preview) {
    public SemanticRenameReview {
        Objects.requireNonNull(status);
        if ((status == SemanticRenameStatus.READY) != (preview != null))
            throw new IllegalArgumentException("Only a ready review has a preview");
    }
}
