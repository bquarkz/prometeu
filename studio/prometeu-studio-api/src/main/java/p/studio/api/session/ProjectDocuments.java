package p.studio.api.session;

import java.io.IOException;
import java.text.Normalizer;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import p.studio.api.project.ProjectSourceReader;

/** One session's editable project files. File reads and saves run on a worker. */
public interface ProjectDocuments {
    default void setSceneOperationBarrier(Supplier<CompletionStage<Void>> barrier) {}

    /** Saves the accepted Scene revisions. */
    default CompletionStage<Void> saveScenes() {
        return CompletableFuture.failedFuture(
                new UnsupportedOperationException("Scene saving is unavailable"));
    }

    default CompletionStage<Boolean> hasUnsavedScenes() {
        return CompletableFuture.completedFuture(false);
    }

    default CompletionStage<Void> discardSceneChanges() {
        return CompletableFuture.failedFuture(
                new UnsupportedOperationException("Discarding Scene changes is unavailable"));
    }

    record SceneConflict(String name, long revision, String localText, String externalText) {}

    enum SceneConflictChoice {
        KEEP_LOCAL,
        LOAD_EXTERNAL
    }

    default CompletionStage<List<SceneConflict>> sceneConflicts() {
        return CompletableFuture.completedFuture(List.of());
    }

    default CompletionStage<Void> resolveSceneConflict(
            SceneConflict conflict, SceneConflictChoice choice) {
        return CompletableFuture.failedFuture(
                new UnsupportedOperationException("Scene conflict resolution is unavailable"));
    }

    /** Waits for Scene publication and fails if a Scene needs attention before project close. */
    default CompletionStage<Void> prepareSceneClose() {
        return CompletableFuture.completedFuture(null);
    }

    /** Supplies explicit UI approval for line-ending conversions during automation handoff. */
    default void setHandoffConversionConfirmation(
            Function<List<String>, CompletionStage<Boolean>> confirmation) {}

    default Optional<ProjectDocumentRecovery> recovery() {
        return Optional.empty();
    }

    /** Present only when this session can safely publish and undo semantic renames. */
    default Optional<ProjectSemanticRename> semanticRename() {
        return Optional.empty();
    }

    sealed interface Preparation permits Prepared, Problem {}

    /** Opaque admission scoped to the session that prepared it. */
    non-sealed interface Prepared extends Preparation, AutoCloseable {
        /** Releases an unused admission; harmless after it has been opened. */
        @Override
        default void close() {}
    }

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
            List<WorkspaceFileEdit> persistedFiles,
            WorkspaceEditValidation validation) {
        public WorkspaceEdit(
                List<Document> documents,
                List<WorkspaceFileEdit> files,
                WorkspaceEditValidation validation) {
            this(documents, files, List.of(), validation);
        }

        public WorkspaceEdit {
            documents = List.copyOf(documents);
            files = List.copyOf(files);
            persistedFiles = List.copyOf(persistedFiles);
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
        FAILED,
        UNCERTAIN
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

    /** Whether interactive semantic workspace edits are available. */
    default boolean supportsWorkspaceEdits() {
        return false;
    }

    /** Captures the exact writable target baselines on a worker without opening editors. */
    default WorkspaceEditPreparation prepareWorkspaceEdit(
            WorkspaceEdit edit, BooleanSupplier cancelled) {
        return new WorkspaceEditProblem("Workspace edits are unavailable");
    }

    /**
     * Prepares one open buffer edit on a worker against the supplied target revision. The session
     * captures the other documents needed to validate publication.
     */
    default WorkspaceEditPreparation prepareSingleDocumentWorkspaceEdit(
            Document target,
            WorkspaceFileEdit edit,
            WorkspaceEditValidation validation,
            BooleanSupplier cancelled) {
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

    /** Publishes a resource edit with the locations needed to review an uncertain result. */
    default WorkspaceEditResult publishResourceEdit(
            WorkspaceEditPreview preview,
            ResourceEditContext context,
            BooleanSupplier cancelled,
            Runnable publication) {
        return publishResourceEdit(preview, cancelled, publication);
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

    /** A worker-observed unresolved publication requiring explicit review. */
    interface FileIntentReview {
        String operation();

        String path();

        Optional<ProjectSourceReader.Snapshot> current();

        default Optional<UUID> transactionId() {
            return Optional.empty();
        }

        default List<String> resourcePaths() {
            return List.of();
        }

        default List<String> sourcePaths() {
            return List.of();
        }

        default List<String> resourceObservedEntries() {
            return List.of();
        }

        default Optional<String> resourceLabel() {
            return Optional.empty();
        }

        default Optional<String> destinationPath() {
            return Optional.empty();
        }

        default Optional<ProjectSourceReader.Snapshot> destinationCurrent() {
            return Optional.empty();
        }
    }

    /** Returns reviewable intents. Unreadable observations must remain unresolved. */
    default List<FileIntentReview> reviewFileIntents(BooleanSupplier cancelled) throws IOException {
        return List.of();
    }

    /** Accepts a reviewed relocation without replaying its filesystem operation. */
    default FileResult resolveFileRelocation(FileIntentReview review, BooleanSupplier cancelled) {
        return unsupportedFileOperation();
    }

    /** Retries only in-memory adoption of a committed resource transaction. */
    default WorkspaceEditResult retryResourceAdoption(
            UUID transactionId, BooleanSupplier cancelled) {
        return new WorkspaceEditResult(
                WorkspaceEditStatus.UNSUPPORTED, "Resource adoption is unavailable", List.of());
    }

    /** Retries adoption of an already committed relocation without repeating the file operation. */
    default FileResult retryFileRelocation(String previousPath, BooleanSupplier cancelled) {
        return unsupportedFileOperation();
    }

    /** Accepts a reviewed state only if the current filesystem observation is unchanged. */
    default boolean resolveFileIntent(FileIntentReview review, BooleanSupplier cancelled) {
        return false;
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

        /** Whether reconciliation temporarily blocks editing without closing this editor. */
        default boolean editingBlocked() {
            return false;
        }

        /** Whether the backing source is currently unavailable. */
        default boolean sourceUnavailable() {
            return false;
        }

        /** Whether continuous filesystem observation is currently degraded. */
        default boolean observationDegraded() {
            return false;
        }

        /** Atomically observes accepted text changes, when provided by the backing document. */
        default Optional<ProjectTextObservation> observeTextChanges(
                Consumer<ProjectTextChange> listener) {
            return Optional.empty();
        }

        /** Registers a change signal. The returned action removes the listener. */
        default Runnable observe(Runnable listener) {
            return () -> {};
        }

        default Optional<ProjectDocumentRecovery.Conflict> recoveryConflict() {
            return Optional.empty();
        }

        /** Revalidates the observed disk version and either loads it or keeps the draft. */
        default boolean resolveDiskConflict(
                int expectedRevision, boolean loadDisk, BooleanSupplier cancelled) {
            return false;
        }

        /** Accepts a review for the exact recovered revision before saving a separate copy. */
        default boolean reviewRecoveryConflict(int expectedRevision) {
            return false;
        }

        /** Replaces a UTF-16 range using LF editor coordinates. */
        Document replace(int expectedRevision, int start, int end, String inserted);

        /** Whether saving this revision requires approval to normalize line endings to LF. */
        default boolean conversionRequired() {
            return false;
        }

        /** Saves exactly the requested revision if the disk baseline still matches. */
        SaveResult save(int expectedRevision, BooleanSupplier cancelled);

        /** Saves after explicit approval of any required line-ending conversion. */
        default SaveResult save(
                int expectedRevision, boolean approveConversion, BooleanSupplier cancelled) {
            return save(expectedRevision, cancelled);
        }

        /**
         * Publishes an unbound draft exclusively at a new project-relative destination, on a
         * worker.
         */
        default SaveResult saveAs(
                int expectedRevision, String relativePath, BooleanSupplier cancelled) {
            return new SaveResult(SaveStatus.UNSUPPORTED, "Save As is unavailable");
        }

        /** Saves a copy after explicit approval of any required line-ending conversion. */
        default SaveResult saveAs(
                int expectedRevision,
                String relativePath,
                boolean approveConversion,
                BooleanSupplier cancelled) {
            return saveAs(expectedRevision, relativePath, cancelled);
        }

        /** A first publication that must be reconciled before choosing another destination. */
        default Optional<String> pendingDestination() {
            return Optional.empty();
        }

        /** Closes the exact revision with explicit permission to discard a draft. */
        boolean close(int expectedRevision, boolean discard);
    }
}
