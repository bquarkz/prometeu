package p.studio.api.session;

import java.util.Optional;
import java.util.function.BooleanSupplier;
import p.studio.api.session.ProjectDocuments.Document;
import p.studio.api.session.ProjectDocuments.WorkspaceEditPreview;
import p.studio.api.session.ProjectDocuments.WorkspaceEditResult;
import p.studio.api.session.ProjectLanguageService.Position;

/** Session-owned semantic rename operations. All methods run off the UI thread. */
public interface ProjectSemanticRename {
    SemanticRenameIdentification identify(
            Document document, Position position, BooleanSupplier cancelled);

    SemanticRenameReview analyze(
            SemanticRenameCandidate candidate, String newName, BooleanSupplier cancelled);

    WorkspaceEditResult apply(WorkspaceEditPreview preview, BooleanSupplier cancelled);

    /** Nonblocking in-memory decision for the editor's exact revision. */
    SemanticRenameHistoryAction historyAction(Document document, boolean redo);

    /** In-memory view of the shared command and its current open-editor revisions. */
    Optional<SemanticRenameHistory> history(boolean redo);

    WorkspaceEditResult undo(BooleanSupplier cancelled);

    WorkspaceEditResult redo(BooleanSupplier cancelled);
}
