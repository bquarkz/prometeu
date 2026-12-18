package p.studio.api.session;

import java.text.Normalizer;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import p.studio.api.project.ProjectSourceReader;

/** One session's editable project files. File reads and saves run on a worker. */
public interface ProjectDocuments {
    default Optional<ProjectDocumentRecovery> recovery() {
        return Optional.empty();
    }

    sealed interface Preparation permits Prepared, Problem {}

    /** Opaque admission scoped to the session that prepared it. */
    non-sealed interface Prepared extends Preparation {}

    record Problem(String message) implements Preparation {}

    Preparation prepare(
            ProjectSourceReader.Request request,
            ProjectSourceReader.Snapshot observed,
            BooleanSupplier cancelled);

    Editor open(Prepared prepared);

    /** A replacement in UTF-16 offsets of the exact LF editor text. */
    record WorkspaceTextEdit(int start, int end, String newText) {}

    record WorkspaceFileEdit(String path, String text, List<WorkspaceTextEdit> edits) {
        public WorkspaceFileEdit {
            edits =
                    edits.stream()
                            .sorted(Comparator.comparingInt(WorkspaceTextEdit::start))
                            .toList();
        }
    }

    @FunctionalInterface
    interface WorkspaceEditValidation {
        /** Revalidates semantic inputs on a worker before the document transaction. */
        boolean isCurrent(BooleanSupplier cancelled);
    }

    record WorkspaceEdit(
            List<Document> documents,
            List<WorkspaceFileEdit> files,
            WorkspaceEditValidation validation) {
        public WorkspaceEdit {
            documents = List.copyOf(documents);
            files = List.copyOf(files);
            Objects.requireNonNull(validation);
        }
    }

    sealed interface WorkspaceEditPreparation permits WorkspaceEditPreview, WorkspaceEditProblem {}

    /** An opaque, session-owned preview of one complete edit. */
    non-sealed interface WorkspaceEditPreview extends WorkspaceEditPreparation {
        List<WorkspaceFileEdit> files();
    }

    record WorkspaceEditProblem(String message) implements WorkspaceEditPreparation {}

    record AppliedWorkspaceFile(
            Editor editor,
            Document before,
            Document after,
            List<WorkspaceTextEdit> edits,
            ProjectSourceReader.Snapshot source) {
        public AppliedWorkspaceFile {
            edits = List.copyOf(edits);
        }
    }

    enum WorkspaceEditStatus {
        APPLIED,
        STALE,
        BUSY,
        CONFLICT,
        UNSUPPORTED,
        CANCELLED,
        FAILED
    }

    record WorkspaceEditResult(
            WorkspaceEditStatus status, String message, List<AppliedWorkspaceFile> files) {
        public WorkspaceEditResult {
            files = List.copyOf(files);
        }

        public boolean success() {
            return status == WorkspaceEditStatus.APPLIED;
        }
    }

    /** Captures the exact writable target baselines on a worker without opening editors. */
    default WorkspaceEditPreparation prepareWorkspaceEdit(
            WorkspaceEdit edit, BooleanSupplier cancelled) {
        return new WorkspaceEditProblem("Workspace edits are unavailable");
    }

    /** Applies all replacements as one document transaction on a worker. */
    default WorkspaceEditResult applyWorkspaceEdit(
            WorkspaceEditPreview preview, BooleanSupplier cancelled) {
        return new WorkspaceEditResult(
                WorkspaceEditStatus.UNSUPPORTED, "Workspace edits are unavailable", List.of());
    }

    /**
     * Publishes resource/source files after revalidation, then adopts the semantic edits in open
     * buffers.
     */
    default WorkspaceEditResult publishResourceEdit(
            WorkspaceEditPreview preview, BooleanSupplier cancelled, Runnable publication) {
        return new WorkspaceEditResult(
                WorkspaceEditStatus.UNSUPPORTED,
                "Resource transactions are unavailable",
                List.of());
    }

    /** Creates an editable, unbound document without performing filesystem I/O. */
    default Editor createDraft() {
        throw new UnsupportedOperationException("Draft creation is unavailable");
    }

    sealed interface DeletePreparation permits DeletePreview, DeleteProblem {}

    /** A session-scoped, worker-prepared view of the exact source to delete. */
    non-sealed interface DeletePreview extends DeletePreparation {
        String path();

        String sourceId();

        Optional<Integer> openRevision();

        boolean dirty();
    }

    record DeleteProblem(String message) implements DeletePreparation {}

    sealed interface MovePreparation permits MovePreview, MoveProblem {}

    /** Exact source and exclusive destination reserved only upon confirmation. */
    non-sealed interface MovePreview extends MovePreparation {
        String path();

        String sourceId();

        String destinationPath();

        Optional<Integer> openRevision();

        boolean dirty();
    }

    record MoveProblem(String message) implements MovePreparation {}

    default MovePreparation prepareMove(
            ProjectSourceReader.Request request, String destination, BooleanSupplier cancelled) {
        return new MoveProblem("Moving project files is unavailable");
    }

    default FileResult move(MovePreview preview, BooleanSupplier cancelled) {
        return unsupportedFileOperation();
    }

    /** An opaque, session-scoped reversal of a file operation. */
    interface FileUndo {}

    enum FileEffect {
        NONE,
        CREATED,
        DELETED,
        RESTORED,
        MOVED
    }

    record FileRelocation(
            String previousSourceId,
            String previousPath,
            Optional<Document> document,
            Optional<ProjectSourceReader.Snapshot> source) {}

    /** A known filesystem effect can accompany an uncertain verification result. */
    record FileResult(
            SaveStatus status,
            String message,
            FileEffect effect,
            String path,
            String sourceId,
            Optional<FileUndo> undo,
            Optional<FileRelocation> relocation) {
        public FileResult(
                SaveStatus status,
                String message,
                FileEffect effect,
                String path,
                String sourceId,
                Optional<FileUndo> undo) {
            this(status, message, effect, path, sourceId, undo, Optional.empty());
        }

        public boolean success() {
            return status == SaveStatus.SAVED;
        }
    }

    default DeletePreparation prepareDelete(
            ProjectSourceReader.Request request, BooleanSupplier cancelled) {
        return new DeleteProblem("File deletion is unavailable");
    }

    default FileResult delete(DeletePreview preview, BooleanSupplier cancelled) {
        return unsupportedFileOperation();
    }

    /** Creates a new project file exclusively, without opening an editor. */
    default FileResult create(String relativePath, String text, BooleanSupplier cancelled) {
        return unsupportedFileOperation();
    }

    default FileResult undo(FileUndo undo, BooleanSupplier cancelled) {
        return unsupportedFileOperation();
    }

    private static FileResult unsupportedFileOperation() {
        return new FileResult(
                SaveStatus.UNSUPPORTED,
                "File operation is unavailable",
                FileEffect.NONE,
                "",
                "",
                Optional.empty());
    }

    /**
     * Conservatively groups case and Unicode spelling variants when reserving live destinations.
     */
    static String destinationAliasKey(String path) {
        final var canonical = Normalizer.normalize(path, Normalizer.Form.NFC);
        final var folded =
                canonical
                        .toLowerCase(Locale.ROOT)
                        .toUpperCase(Locale.ROOT)
                        .toLowerCase(Locale.ROOT);
        return Normalizer.normalize(folded, Normalizer.Form.NFC);
    }

    /** The path and canonical source ID are absent for an unnamed draft. */
    record Document(
            String id,
            String path,
            String languageId,
            UUID binding,
            int revision,
            String text,
            boolean dirty,
            boolean available,
            String sourceId) {
        public Document(
                String id,
                String path,
                String languageId,
                UUID binding,
                int revision,
                String text,
                boolean dirty,
                boolean available) {
            this(
                    id,
                    path,
                    languageId,
                    binding,
                    revision,
                    text,
                    dirty,
                    available,
                    path == null ? null : id);
        }

        /** Whether this version has an admitted backing source. */
        public boolean bound() {
            return path != null;
        }
    }

    enum SaveStatus {
        SAVED,
        UNCHANGED,
        STALE,
        BUSY,
        CONFLICT,
        UNSUPPORTED,
        CANCELLED,
        FAILED,
        UNCERTAIN,
        DESTINATION_REQUIRED
    }

    record Receipt(String id, String path, UUID binding, int revision, String sha256) {}

    /**
     * A successful first binding includes the published source used to initialize its presentation.
     */
    record SaveResult(
            SaveStatus status,
            String message,
            Optional<Receipt> receipt,
            Optional<ProjectSourceReader.Snapshot> source) {
        public SaveResult(SaveStatus status, String message) {
            this(status, message, Optional.empty());
        }

        public SaveResult(SaveStatus status, String message, Optional<Receipt> receipt) {
            this(status, message, receipt, Optional.empty());
        }

        public boolean success() {
            return status == SaveStatus.SAVED || status == SaveStatus.UNCHANGED;
        }
    }

    interface Editor {
        Document snapshot();

        default Optional<ProjectDocumentRecovery.Conflict> recoveryConflict() {
            return Optional.empty();
        }

        /** Accepts a review for the exact recovered revision before saving a separate copy. */
        default boolean reviewRecoveryConflict(int expectedRevision) {
            return false;
        }

        /** Replaces a UTF-16 range using LF editor coordinates. */
        Document replace(int expectedRevision, int start, int end, String inserted);

        /** Saves exactly the requested revision if the disk baseline still matches. */
        SaveResult save(int expectedRevision, BooleanSupplier cancelled);

        /**
         * Publishes an unbound draft exclusively at a new project-relative destination, on a
         * worker.
         */
        default SaveResult saveAs(
                int expectedRevision, String relativePath, BooleanSupplier cancelled) {
            return new SaveResult(SaveStatus.UNSUPPORTED, "Save As is unavailable");
        }

        /** A first publication that must be reconciled before choosing another destination. */
        default Optional<String> pendingDestination() {
            return Optional.empty();
        }

        /** Closes the exact revision with explicit permission to discard a draft. */
        boolean close(int expectedRevision, boolean discard);
    }
}
