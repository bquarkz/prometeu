package p.studio.core.session;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import p.studio.api.automation.ControlDeniedException;
import p.studio.api.automation.DocumentHandoff;
import p.studio.api.operation.OperationExecutor;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.project.ProjectSourceReader.Format;
import p.studio.api.project.ProjectSourceReader.LineEndings;
import p.studio.api.project.ProjectSourceReader.Origin;
import p.studio.api.project.ProjectSourceReader.Request;
import p.studio.api.project.ProjectSourceReader.Snapshot;
import p.studio.api.session.ProjectDocumentRecovery;
import p.studio.api.session.ProjectDocumentRecovery.Conflict;
import p.studio.api.session.ProjectDocumentRecovery.Layout;
import p.studio.api.session.ProjectDocumentRecovery.Tab;
import p.studio.api.session.ProjectDocuments;
import p.studio.core.project.ProjectSourceFileReader;
import p.studio.core.project.ProjectSourceFileReader.Creation;
import p.studio.core.project.ProjectSourceFileReader.DeletionSource;
import p.studio.core.project.ProjectSourceFileReader.LocalSource;
import p.studio.core.project.ProjectSourceFileReader.Publication;
import p.studio.core.project.ProjectSourceFileReader.VacantDestination;
import p.studio.core.project.ProjectSourceFileReader.WriteFailure;
import p.studio.core.project.SourceText;
import p.studio.core.project.SourceText.ReadFailure;

final class DefaultProjectDocuments implements ProjectDocuments {
    private static final class Admission implements Prepared {
        final DefaultProjectDocuments owner;
        final Request request;
        final LocalSource source;
        final long fileEpoch;
        final long controlGeneration;
        boolean opened;

        Admission(
                DefaultProjectDocuments owner,
                Request request,
                LocalSource source,
                long fileEpoch,
                long controlGeneration) {
            this.owner = owner;
            this.request = request;
            this.source = source;
            this.fileEpoch = fileEpoch;
            this.controlGeneration = controlGeneration;
        }
    }

    private record PendingPublication(Publication publication, String text, int revision) {}

    private record PendingFirst(
            String path, String sourceId, Publication publication, String text, int revision) {}

    private record PendingCopy(
            FileTarget target, Publication publication, String text, int revision) {}

    private record FileTarget(String path, String sourceId) {
        String key() {
            return ProjectDocuments.destinationAliasKey(sourceId);
        }
    }

    private record HandoffSave(Buffer buffer, Document document) {}

    private record EditorCapture(Buffer buffer, int revision, boolean dirty) {}

    private record DeletePlan(
            DefaultProjectDocuments owner,
            Request request,
            FileTarget target,
            DeletionSource original,
            EditorCapture editor,
            long epoch)
            implements DeletePreview {
        @Override
        public String path() {
            return target.path();
        }

        @Override
        public String sourceId() {
            return target.sourceId();
        }

        @Override
        public Optional<Integer> openRevision() {
            return Optional.ofNullable(editor).map(EditorCapture::revision);
        }

        @Override
        public boolean dirty() {
            return editor != null && editor.dirty();
        }
    }

    private record MovePlan(
            DefaultProjectDocuments owner,
            Request request,
            FileTarget from,
            FileTarget to,
            DeletionSource original,
            VacantDestination destination,
            EditorCapture editor,
            long fromEpoch,
            long toEpoch,
            long controlGeneration,
            AtomicBoolean claimed)
            implements MovePreview {
        @Override
        public String path() {
            return from.path();
        }

        @Override
        public String sourceId() {
            return from.sourceId();
        }

        @Override
        public String destinationPath() {
            return to.path();
        }

        @Override
        public Optional<Integer> openRevision() {
            return Optional.ofNullable(editor).map(EditorCapture::revision);
        }

        @Override
        public boolean dirty() {
            return editor != null && editor.dirty();
        }
    }

    private record MoveReversal(
            DefaultProjectDocuments owner,
            LocalSource relocated,
            FileTarget prior,
            DeletionSource original,
            AtomicBoolean used)
            implements FileUndo {}

    private static final class CopyOriginChanged extends IOException {}

    private static final class FileReversal implements FileUndo {
        final DefaultProjectDocuments owner;
        final FileTarget target;
        final DeletionSource deleted;
        final Creation created;
        Publication pendingRestore;
        boolean used;

        FileReversal(
                DefaultProjectDocuments owner,
                FileTarget target,
                DeletionSource deleted,
                Creation created) {
            this.owner = owner;
            this.target = target;
            this.deleted = deleted;
            this.created = created;
        }
    }

    @FunctionalInterface
    private interface FileOperation {
        FileResult run(BooleanSupplier cancelled) throws IOException;
    }

    private final ProjectSourceReader reader;
    private final ProjectSourceFileReader files;
    private final OperationExecutor operations;
    private final DefaultAutomationSession automation;
    private final Recovery recovery;
    private final Map<String, Buffer> buffers = new LinkedHashMap<>();
    private final Map<String, Buffer> sources = new LinkedHashMap<>();
    private final Map<String, Buffer> firstDestinations = new LinkedHashMap<>();
    private final Set<String> fileReservations = new HashSet<>();
    private final Map<String, Long> fileEpochs = new LinkedHashMap<>();
    private volatile boolean admissionsClosed;
    private boolean disposed;
    private int lastRevision;

    DefaultProjectDocuments(
            Path root,
            ProjectSourceReader reader,
            OperationExecutor operations,
            DefaultAutomationSession automation) {
        this(new ProjectSourceFileReader(root), reader, operations, automation, phase -> {});
    }

    DefaultProjectDocuments(
            ProjectSourceFileReader files,
            ProjectSourceReader reader,
            OperationExecutor operations,
            DefaultAutomationSession automation,
            PrivateDocumentJournal.Fault journalFault) {
        this.reader = reader;
        this.files = files;
        this.operations = operations;
        this.automation = automation;
        this.recovery = new Recovery(journalFault);
    }

    @Override
    public Optional<ProjectDocumentRecovery> recovery() {
        return Optional.of(recovery);
    }

    @Override
    public Preparation prepare(Request request, Snapshot observed, BooleanSupplier cancelled) {
        checkCancelled(cancelled);
        if (admissionsClosed) return new Problem("Project documents are closed");
        if (request instanceof ProjectSourceReader.InstalledSource
                || observed.origin() != Origin.PROJECT) {
            return new Problem("");
        }
        if (!editable(observed)) return new Problem("Mixed line endings are read-only");
        final long generation = automation.documentPreparationGeneration();
        if (generation < 0) return new Problem("Manual editing is paused");
        final var key = ProjectDocuments.destinationAliasKey(observed.id());
        final long epoch = sourceEpoch(key);
        if (!observed.equals(reader.read(request, cancelled)))
            return new Problem("Source changed during opening");
        try {
            final var local =
                    files.observeForEdit(observed.path(), observed.languageId(), cancelled);
            checkCancelled(cancelled);
            return !admissionsClosed
                            && sourceEpoch(key) == epoch
                            && observed.equals(local.snapshot())
                            && automation.documentPreparationGeneration() == generation
                    ? new Admission(this, request, local, epoch, generation)
                    : new Problem("Source changed during opening");
        } catch (WriteFailure unavailable) {
            return new Problem(unavailable.getMessage());
        } catch (IOException
                | DirectoryIteratorException
                | SecurityException
                | UnsupportedOperationException unavailable) {
            return new Problem("Safe editing is unavailable for this source");
        }
    }

    @Override
    public Editor open(Prepared prepared) {
        if (!(prepared instanceof Admission admission) || admission.owner != this) {
            throw new IllegalArgumentException("Invalid document admission");
        }
        try (var lease = automation.enterManual()) {
            if (automation.documentPreparationGeneration() != admission.controlGeneration) {
                throw new IllegalStateException("Project control changed during opening");
            }
            synchronized (this) {
                if (admission.opened)
                    throw new IllegalArgumentException("Invalid document admission");
                if (admissionsClosed || disposed)
                    throw new IllegalStateException("Project documents are closed");
                final var sourceId = admission.source.snapshot().id();
                final var key = ProjectDocuments.destinationAliasKey(sourceId);
                if (admission.fileEpoch != sourceEpoch(key) || fileReservations.contains(key)) {
                    throw new IllegalStateException("Source changed during opening");
                }
                final var existing = sources.get(sourceId);
                final var first = firstDestinations.get(key);
                if (first != null
                        && (first != existing
                                || first.baseline == null
                                || !sourceId.equals(first.baseline.snapshot().id()))) {
                    throw new IllegalStateException(
                            "Another document holds this Save As destination");
                }
                admission.opened = true;
                if (existing != null) return existing;
                final var opened =
                        new Buffer(
                                admission,
                                buffers.containsKey(sourceId)
                                        ? "document:" + UUID.randomUUID()
                                        : sourceId);
                buffers.put(opened.id, opened);
                sources.put(sourceId, opened);
                return opened;
            }
        }
    }

    private record WorkspaceTarget(
            WorkspaceFileEdit file,
            Request request,
            LocalSource baseline,
            long epoch,
            String updated) {
        String sourceId() {
            return baseline.snapshot().id();
        }

        String key() {
            return ProjectDocuments.destinationAliasKey(sourceId());
        }
    }

    private static final class WorkspacePlan implements WorkspaceEditPreview {
        final DefaultProjectDocuments owner;
        final WorkspaceEdit edit;
        final List<WorkspaceTarget> targets;
        final long controlGeneration;
        final int revisionGeneration;
        final AtomicBoolean claimed = new AtomicBoolean();

        WorkspacePlan(
                DefaultProjectDocuments owner,
                WorkspaceEdit edit,
                List<WorkspaceTarget> targets,
                long controlGeneration,
                int revisionGeneration) {
            this.owner = owner;
            this.edit = edit;
            this.targets = List.copyOf(targets);
            this.controlGeneration = controlGeneration;
            this.revisionGeneration = revisionGeneration;
        }

        @Override
        public List<WorkspaceFileEdit> files() {
            return targets.stream().map(WorkspaceTarget::file).toList();
        }
    }

    @Override
    public WorkspaceEditPreparation prepareWorkspaceEdit(
            WorkspaceEdit edit, BooleanSupplier cancelled) {
        try {
            checkCancelled(cancelled);
            final long generation = automation.documentPreparationGeneration();
            final int revisionGeneration;
            synchronized (this) {
                if (generation < 0 || !workspaceDocumentsMatch(edit)) {
                    return new WorkspaceEditProblem(
                            "The editor workspace changed while preparing the edit");
                }
                revisionGeneration = lastRevision;
            }

            final var targets = new ArrayList<WorkspaceTarget>();
            final var keys = new HashSet<String>();
            long bytes = 0;
            for (final var file : edit.files()) {
                final var request = new ProjectSourceReader.FileEntry(file.path());
                if (!(reader.read(request, cancelled) instanceof Snapshot observed)
                        || !editable(observed)
                        || !file.path().equals(observed.path())) {
                    return new WorkspaceEditProblem(
                            "Edit target is outside editable project sources: " + file.path());
                }
                final var epoch = sourceEpoch(ProjectDocuments.destinationAliasKey(observed.id()));
                final var baseline =
                        files.observeForEdit(observed.path(), observed.languageId(), cancelled);
                if (!observed.equals(baseline.snapshot())) {
                    return new WorkspaceEditProblem("Edit target changed on disk: " + file.path());
                }
                final var updated =
                        file.edits().isEmpty()
                                ? file.text()
                                : SourceText.applyEditorReplacements(
                                        file.text(), file.edits(), cancelled);
                bytes += SourceText.validateEditor(updated, observed.format(), cancelled);
                if (bytes > 32L * 1024 * 1024)
                    return new WorkspaceEditProblem("The edit exceeds the workspace size limit");
                final var target = new WorkspaceTarget(file, request, baseline, epoch, updated);
                if (!keys.add(target.key()))
                    return new WorkspaceEditProblem("Edit targets alias the same file");
                targets.add(target);
            }
            final var plan = new WorkspacePlan(this, edit, targets, generation, revisionGeneration);
            final boolean current;
            synchronized (this) {
                current = workspacePlanMatches(plan);
            }
            if (!current || generation != automation.documentPreparationGeneration()) {
                return new WorkspaceEditProblem(
                        "The editor workspace changed while preparing the edit");
            }
            return plan;
        } catch (CancellationException failure) {
            return new WorkspaceEditProblem("Edit cancelled");
        } catch (WriteFailure failure) {
            return new WorkspaceEditProblem(failure.getMessage());
        } catch (ReadFailure failure) {
            return new WorkspaceEditProblem(
                    "An edit target cannot be saved as supported UTF-8 text");
        } catch (IllegalArgumentException failure) {
            return new WorkspaceEditProblem(
                    "The edit contains invalid paths or replacement ranges");
        } catch (IOException
                | DirectoryIteratorException
                | SecurityException
                | UnsupportedOperationException failure) {
            return new WorkspaceEditProblem(
                    "An edit target could not be verified for safe editing");
        }
    }

    @Override
    public WorkspaceEditResult applyWorkspaceEdit(
            WorkspaceEditPreview preview, BooleanSupplier cancelled) {
        return applyWorkspaceEdit(preview, cancelled, null);
    }

    @Override
    public WorkspaceEditResult publishResourceEdit(
            WorkspaceEditPreview preview, BooleanSupplier cancelled, Runnable publication) {
        return applyWorkspaceEdit(
                preview, cancelled, java.util.Objects.requireNonNull(publication));
    }

    private WorkspaceEditResult applyWorkspaceEdit(
            WorkspaceEditPreview preview, BooleanSupplier cancelled, Runnable publication) {
        if (!(preview instanceof WorkspacePlan plan)
                || plan.owner != this
                || !plan.claimed.compareAndSet(false, true)) {
            return workspaceFailure(WorkspaceEditStatus.STALE, "The edit preview has expired");
        }
        try (var lease = automation.enterManual()) {
            final var closing = new AtomicBoolean();
            lease.onProjectClose(() -> closing.set(true));
            final BooleanSupplier invalid = () -> closing.get() || cancelled.getAsBoolean();
            checkCancelled(invalid);
            if (plan.controlGeneration != automation.documentPreparationGeneration()) {
                return workspaceFailure(
                        WorkspaceEditStatus.STALE,
                        "Project control changed after the edit preview");
            }
            if (!workspaceDocumentsMatch(plan.edit) || !plan.edit.validation().isCurrent(invalid)) {
                return workspaceFailure(
                        WorkspaceEditStatus.STALE, "The edit inputs changed after the preview");
            }
            for (final var target : plan.targets) {
                final var original = target.baseline();
                final var snapshot = original.snapshot();
                final var observed = reader.read(target.request(), invalid);
                final var verified =
                        files.observeForEdit(snapshot.path(), snapshot.languageId(), invalid);
                if (!snapshot.equals(observed)
                        || !ProjectSourceFileReader.sameBaseline(original, verified)) {
                    return workspaceFailure(
                            WorkspaceEditStatus.STALE,
                            "An edit target changed on disk: " + snapshot.path());
                }
            }
            // Close and handoff linearize with the in-memory commit through the automation monitor.
            synchronized (automation) {
                synchronized (this) {
                    checkCancelled(invalid);
                    if (plan.controlGeneration != automation.documentPreparationGeneration()
                            || !workspacePlanMatches(plan)) {
                        return workspaceFailure(
                                WorkspaceEditStatus.STALE,
                                "The editor workspace changed after the preview");
                    }
                    if (publication == null) return commitWorkspaceEdit(plan);
                    int needed = plan.targets.size();
                    for (var target : plan.targets)
                        if (!sources.containsKey(target.sourceId())) needed++;
                    if (lastRevision > Integer.MAX_VALUE - needed)
                        return workspaceFailure(
                                WorkspaceEditStatus.FAILED, "Editor revision limit reached");
                    publication.run();
                    var result = commitWorkspaceEdit(plan);
                    for (var applied : result.files()) {
                        var buffer = (Buffer) applied.editor();
                        buffer.baseline =
                                files.observeForEdit(buffer.path, buffer.language, () -> false);
                        buffer.savedText = normalize(buffer.baseline.snapshot().text());
                    }
                    return new WorkspaceEditResult(
                            result.status(),
                            result.message(),
                            result.files().stream()
                                    .map(file ->
                                            new AppliedWorkspaceFile(
                                                    file.editor(),
                                                    file.before(),
                                                    file.editor().snapshot(),
                                                    file.edits(),
                                                    file.source()))
                                    .toList());
                }
            }
        } catch (ControlDeniedException denied) {
            return workspaceFailure(WorkspaceEditStatus.BUSY, denied.getMessage());
        } catch (CancellationException failure) {
            return workspaceFailure(WorkspaceEditStatus.CANCELLED, "Edit cancelled");
        } catch (IOException
                | DirectoryIteratorException
                | SecurityException
                | UnsupportedOperationException failure) {
            return workspaceFailure(
                    WorkspaceEditStatus.CONFLICT, "An edit target is no longer safely editable");
        }
    }

    private synchronized boolean workspaceDocumentsMatch(WorkspaceEdit edit) {
        return !admissionsClosed
                && !disposed
                && edit.documents()
                        .equals(
                                buffers.values().stream()
                                        .filter(buffer -> buffer.baseline != null)
                                        .map(Buffer::snapshot)
                                        .toList());
    }

    private boolean workspacePlanMatches(WorkspacePlan plan) {
        if (lastRevision != plan.revisionGeneration || !workspaceDocumentsMatch(plan.edit))
            return false;
        for (final var target : plan.targets) {
            if (fileReservations.contains(target.key())
                    || sourceEpoch(target.key()) != target.epoch()) return false;
            final var exact = sources.get(target.sourceId());
            final var first = firstDestinations.get(target.key());
            if (first != null && (first != exact || first.baseline == null)) return false;
            if (sources.keySet().stream()
                    .anyMatch(id ->
                            !id.equals(target.sourceId())
                                    && ProjectDocuments.destinationAliasKey(id)
                                            .equals(target.key()))) return false;
            if (exact != null
                    && (exact.baseline == null
                            || exact.saving
                            || exact.discarding
                            || exact.uncertain != null
                            || !ProjectSourceFileReader.sameBaseline(
                                    exact.baseline, target.baseline()))) return false;
            final var text =
                    exact == null ? normalize(target.baseline().snapshot().text()) : exact.text;
            if (!target.file().text().equals(text)) return false;
        }
        return true;
    }

    private WorkspaceEditResult commitWorkspaceEdit(WorkspacePlan plan) {
        int revisions = plan.targets.size();
        for (final var target : plan.targets) {
            if (!sources.containsKey(target.sourceId())) revisions++;
        }
        if (lastRevision > Integer.MAX_VALUE - revisions) {
            return workspaceFailure(WorkspaceEditStatus.FAILED, "Editor revision limit reached");
        }
        final var applied = new ArrayList<AppliedWorkspaceFile>();
        for (final var target : plan.targets) {
            final var sourceId = target.sourceId();
            var buffer = sources.get(sourceId);
            if (buffer == null) {
                final var admission =
                        new Admission(
                                this,
                                target.request(),
                                target.baseline(),
                                target.epoch(),
                                plan.controlGeneration);
                buffer =
                        new Buffer(
                                admission,
                                buffers.containsKey(sourceId)
                                        ? "document:" + UUID.randomUUID()
                                        : sourceId);
                buffers.put(buffer.id, buffer);
                sources.put(sourceId, buffer);
            }
            final var before = buffer.snapshot();
            buffer.text = target.updated();
            buffer.revision = nextRevision();
            applied.add(
                    new AppliedWorkspaceFile(
                            buffer,
                            before,
                            buffer.snapshot(),
                            target.file().edits(),
                            target.baseline().snapshot()));
        }
        return new WorkspaceEditResult(WorkspaceEditStatus.APPLIED, "", applied);
    }

    private static WorkspaceEditResult workspaceFailure(
            WorkspaceEditStatus status, String message) {
        return new WorkspaceEditResult(status, message, List.of());
    }

    @Override
    public Editor createDraft() {
        try (var lease = automation.enterManual()) {
            synchronized (this) {
                if (admissionsClosed || disposed)
                    throw new IllegalStateException("Project documents are closed");
                final var draft = new Buffer();
                buffers.put(draft.id, draft);
                return draft;
            }
        }
    }

    @Override
    public DeletePreparation prepareDelete(Request request, BooleanSupplier cancelled) {
        try {
            checkCancelled(cancelled);
            if (admissionsClosed) return new DeleteProblem("Project documents are closed");
            if (request instanceof ProjectSourceReader.InstalledSource
                    || !(reader.read(request, cancelled) instanceof Snapshot observed)
                    || observed.origin() != Origin.PROJECT) {
                return new DeleteProblem("Select a writable file from this project");
            }
            final var target = new FileTarget(observed.path(), observed.id());
            final long epoch = sourceEpoch(target.key());
            final var original =
                    files.observeForDelete(target.path(), observed.languageId(), cancelled);
            if (!observed.equals(original.source().snapshot()))
                return new DeleteProblem("The file changed on disk");
            synchronized (this) {
                if (admissionsClosed || disposed)
                    return new DeleteProblem("Project documents are closed");
                if (fileReservations.contains(target.key()))
                    return new DeleteProblem("The file is busy");
                if (sourceEpoch(target.key()) != epoch)
                    return new DeleteProblem("The file changed on disk");
                return new DeletePlan(
                        this, request, target, original, captureEditor(target), epoch);
            }
        } catch (WriteFailure | UnsupportedOperationException failure) {
            return new DeleteProblem(failure.getMessage());
        } catch (CancellationException failure) {
            return new DeleteProblem("Delete preparation cancelled");
        } catch (IOException
                | DirectoryIteratorException
                | InvalidPathException
                | SecurityException failure) {
            return new DeleteProblem("The file could not be prepared for safe deletion");
        }
    }

    @Override
    public FileResult delete(DeletePreview preview, BooleanSupplier cancelled) {
        if (!(preview instanceof DeletePlan plan) || plan.owner() != this) {
            return fileResult(SaveStatus.STALE, "The deletion preview has expired", null);
        }
        return mutateFile(
                plan.target(),
                cancelled,
                invalid -> {
                    if (plan.epoch() != sourceEpoch(plan.target().key())) {
                        return fileResult(
                                SaveStatus.STALE,
                                "The deletion preview has expired",
                                plan.target());
                    }
                    if (!plan.original()
                            .source()
                            .snapshot()
                            .equals(reader.read(plan.request(), invalid))) {
                        return fileResult(
                                SaveStatus.CONFLICT,
                                "The file changed during confirmation",
                                plan.target());
                    }
                    return removeFile(plan.target(), plan.original(), plan.editor(), invalid, true);
                });
    }

    @Override
    public MovePreparation prepareMove(
            Request request, String destination, BooleanSupplier cancelled) {
        try {
            checkCancelled(cancelled);
            final long generation = automation.documentPreparationGeneration();
            if (generation < 0 || admissionsClosed)
                return new MoveProblem("Manual editing is unavailable");
            if (request instanceof ProjectSourceReader.InstalledSource
                    || !(reader.read(request, cancelled) instanceof Snapshot observed)
                    || !editable(observed))
                return new MoveProblem("Select a writable file from this project");
            final var from = new FileTarget(observed.path(), observed.id());
            final var to = new FileTarget(destination, files.newSourceId(destination));
            if (from.key().equals(to.key()))
                return new MoveProblem("Choose a distinct destination without an alias collision");
            final long fromEpoch = sourceEpoch(from.key());
            final long toEpoch = sourceEpoch(to.key());
            final var original =
                    files.observeForDelete(from.path(), observed.languageId(), cancelled);
            final var vacant = files.prepareDestination(to.path(), cancelled);
            if (!observed.equals(original.source().snapshot())
                    || generation != automation.documentPreparationGeneration()) {
                return new MoveProblem("The source or project control changed during preparation");
            }
            synchronized (this) {
                if (admissionsClosed
                        || disposed
                        || sourceEpoch(from.key()) != fromEpoch
                        || sourceEpoch(to.key()) != toEpoch
                        || fileReservations.contains(from.key())
                        || fileReservations.contains(to.key())
                        || hasDestination(to))
                    return new MoveProblem("The source or destination is busy");
                return new MovePlan(
                        this,
                        request,
                        from,
                        to,
                        original,
                        vacant,
                        captureEditor(from),
                        fromEpoch,
                        toEpoch,
                        generation,
                        new AtomicBoolean());
            }
        } catch (WriteFailure | UnsupportedOperationException failure) {
            return new MoveProblem(failure.getMessage());
        } catch (CancellationException failure) {
            return new MoveProblem("Move preparation cancelled");
        } catch (IOException
                | DirectoryIteratorException
                | InvalidPathException
                | SecurityException failure) {
            return new MoveProblem("The source or destination could not be verified");
        }
    }

    @Override
    public FileResult move(MovePreview preview, BooleanSupplier cancelled) {
        if (!(preview instanceof MovePlan plan)
                || plan.owner() != this
                || !plan.claimed().compareAndSet(false, true)) {
            return fileResult(SaveStatus.STALE, "The move preview has expired", null);
        }
        return mutateFiles(
                plan.from(),
                plan.to(),
                cancelled,
                invalid -> {
                    if (plan.controlGeneration() != automation.documentPreparationGeneration()
                            || plan.fromEpoch() != sourceEpoch(plan.from().key())
                            || plan.toEpoch() != sourceEpoch(plan.to().key())) {
                        return fileResult(
                                SaveStatus.STALE, "The move preview has expired", plan.from());
                    }
                    if (!plan.original()
                            .source()
                            .snapshot()
                            .equals(reader.read(plan.request(), invalid))) {
                        return fileResult(
                                SaveStatus.CONFLICT,
                                "The source changed during confirmation",
                                plan.from());
                    }
                    return performMove(
                            plan.from(),
                            plan.to(),
                            plan.original(),
                            plan.destination(),
                            plan.editor(),
                            invalid,
                            true);
                });
    }

    private FileResult undoMove(MoveReversal undo, BooleanSupplier cancelled) {
        if (undo.owner() != this)
            return fileResult(SaveStatus.STALE, "The undo action has expired", null);
        final var baseline = undo.relocated();
        final var current = new FileTarget(baseline.snapshot().path(), baseline.snapshot().id());
        return mutateFiles(
                current,
                undo.prior(),
                cancelled,
                invalid -> {
                    if (undo.used().get())
                        return fileResult(
                                SaveStatus.STALE, "The undo action is already applied", current);
                    final var original =
                            files.observeForDelete(
                                    current.path(), baseline.snapshot().languageId(), invalid);
                    final var destination = files.prepareDestination(undo.prior().path(), invalid);
                    if (!ProjectSourceFileReader.sameBaseline(original.source(), baseline)
                            || !ProjectSourceFileReader.sameMoveMetadata(undo.original(), original)
                            || !destination
                                    .directoryKeys()
                                    .equals(undo.original().source().directoryKeys())) {
                        return fileResult(
                                SaveStatus.CONFLICT,
                                "The moved file or original destination changed",
                                current);
                    }
                    final EditorCapture editor;
                    synchronized (this) {
                        editor = captureEditor(current);
                    }
                    final var result =
                            performMove(
                                    current,
                                    undo.prior(),
                                    original,
                                    destination,
                                    editor,
                                    invalid,
                                    false);
                    if (result.effect() == FileEffect.MOVED) undo.used().set(true);
                    return result;
                });
    }

    private FileResult performMove(
            FileTarget from,
            FileTarget to,
            DeletionSource original,
            VacantDestination destination,
            EditorCapture expected,
            BooleanSupplier cancelled,
            boolean offerUndo)
            throws IOException {
        final Buffer buffer;
        synchronized (this) {
            if (!Objects.equals(captureEditor(from), expected) || hasDestination(to)) {
                return fileResult(SaveStatus.STALE, "An editor changed during confirmation", from);
            }
            buffer = expected == null ? null : expected.buffer();
            if (buffer != null
                    && (buffer.saving
                            || buffer.discarding
                            || buffer.baseline == null
                            || buffer.uncertain != null
                            || buffer.firstPublication != null
                            || buffer.relocationIntent != null
                            || !ProjectSourceFileReader.sameBaseline(
                                    buffer.baseline, original.source()))) {
                return fileResult(
                        SaveStatus.CONFLICT, "The open editor no longer matches the source", from);
            }
        }
        LocalSource verified = null;
        final var request = new ProjectSourceReader.FileEntry(to.path());
        boolean moved = false;
        try {
            final var published =
                    files.move(
                            original,
                            destination,
                            publication -> {
                                if (buffer != null) {
                                    setRelocationIntent(
                                            buffer,
                                            to,
                                            publication,
                                            buffer.savedText,
                                            buffer.revision,
                                            DocumentCheckpoint.PendingKind.MOVE);
                                }
                            },
                            cancelled);
            moved = true;
            if (reader.read(request, () -> false) instanceof Snapshot observed
                    && editable(observed)
                    && observed.id().equals(to.sourceId())) {
                final var local =
                        files.observeForEdit(to.path(), observed.languageId(), () -> false);
                if (observed.equals(local.snapshot())
                        && ProjectSourceFileReader.sameBaseline(local, published)) verified = local;
            }
        } catch (WriteFailure failure) {
            if (failure.publication() == null && !moved) throw failure;
            moved = true;
        } catch (IOException | RuntimeException failure) {
            if (!moved) throw failure;
        } finally {
            if (!moved && buffer != null) clearRelocationIntent(buffer);
        }
        final Document rebound;
        synchronized (this) {
            if (buffer == null) {
                rebound = null;
            } else if (verified == null) {
                buffer.markRelocationPublished();
                buffer.detachAfterHandoff(null);
                buffer.relocationIntent = null;
                rebound = buffer.snapshot();
            } else {
                buffer.rebindMoved(request, verified);
                rebound = buffer.snapshot();
            }
        }
        if (buffer != null) recovery.persistSourceOperation(buffer);
        final var relocation =
                new FileRelocation(
                        from.sourceId(),
                        from.path(),
                        Optional.ofNullable(rebound),
                        Optional.ofNullable(verified).map(LocalSource::snapshot));
        final var undo =
                verified != null && offerUndo
                        ? new MoveReversal(this, verified, from, original, new AtomicBoolean())
                        : null;
        return new FileResult(
                verified == null ? SaveStatus.UNCERTAIN : SaveStatus.SAVED,
                verified == null ? "The file moved, but verification could not finish" : "",
                FileEffect.MOVED,
                to.path(),
                to.sourceId(),
                Optional.ofNullable(undo),
                Optional.of(relocation));
    }

    private void setRelocationIntent(
            Buffer buffer,
            FileTarget destination,
            Publication publication,
            String text,
            int revision,
            DocumentCheckpoint.PendingKind kind)
            throws IOException {
        synchronized (this) {
            buffer.relocationIntent =
                    new DocumentCheckpoint.Pending(
                            destination.path(),
                            destination.sourceId(),
                            DocumentCheckpoint.Identity.of(publication),
                            text,
                            revision,
                            kind,
                            false);
        }
        if (!recovery.persistSourceOperation(buffer)) {
            throw new IOException("The source operation could not be recorded for recovery");
        }
    }

    private void clearRelocationIntent(Buffer buffer) {
        final boolean wasPending;
        synchronized (this) {
            wasPending = buffer.relocationIntent != null;
            buffer.relocationIntent = null;
        }
        if (wasPending) recovery.persistSourceOperation(buffer);
    }

    @Override
    public FileResult create(String relativePath, String text, BooleanSupplier cancelled) {
        final FileTarget target;
        try {
            target = new FileTarget(relativePath, files.newSourceId(relativePath));
        } catch (IOException | InvalidPathException | SecurityException failure) {
            return fileResult(SaveStatus.CONFLICT, "Choose an editable project destination", null);
        }
        return mutateFile(
                target,
                cancelled,
                invalid -> {
                    if (hasDestination(target))
                        return fileResult(
                                SaveStatus.CONFLICT, "The destination has an editor", target);
                    try {
                        final var created = files.createForMutation(target.path(), text, invalid);
                        return creationResult(target, created, SaveStatus.SAVED, "");
                    } catch (WriteFailure failure) {
                        if (failure.creation() == null) throw failure;
                        return creationResult(
                                target, failure.creation(), failure.status(), failure.getMessage());
                    }
                });
    }

    private FileResult creationResult(
            FileTarget target, Creation created, SaveStatus status, String message) {
        final var undo = new FileReversal(this, target, null, created);
        return fileResult(status, message, target, FileEffect.CREATED, undo);
    }

    @Override
    public FileResult undo(FileUndo undo, BooleanSupplier cancelled) {
        if (undo instanceof MoveReversal move) return undoMove(move, cancelled);
        if (!(undo instanceof FileReversal reversal) || reversal.owner != this) {
            return fileResult(SaveStatus.STALE, "The undo action has expired", null);
        }
        return mutateFile(
                reversal.target,
                cancelled,
                invalid -> {
                    if (reversal.used)
                        return fileResult(
                                SaveStatus.STALE,
                                "The undo action is already applied",
                                reversal.target);
                    if (reversal.created == null) return restoreFile(reversal, invalid);
                    final var original =
                            files.observeForDelete(reversal.target.path(), "text", invalid);
                    if (!reversal.created.matches(original)) {
                        return fileResult(
                                SaveStatus.CONFLICT,
                                "The created file has changed",
                                reversal.target);
                    }
                    final EditorCapture editor;
                    synchronized (this) {
                        editor = captureEditor(reversal.target);
                    }
                    final var result =
                            removeFile(reversal.target, original, editor, invalid, false);
                    if (result.effect() == FileEffect.DELETED) reversal.used = true;
                    return result;
                });
    }

    private FileResult restoreFile(FileReversal undo, BooleanSupplier cancelled)
            throws IOException {
        final var target = undo.target;
        if (hasDestination(target) && undo.pendingRestore == null) {
            return fileResult(SaveStatus.CONFLICT, "The destination has an editor", target);
        }
        try {
            if (undo.pendingRestore == null) {
                files.restore(undo.deleted, cancelled);
            } else {
                try {
                    files.reconcileRestored(undo.deleted, undo.pendingRestore, cancelled);
                } catch (NoSuchFileException absent) {
                    if (hasDestination(target)) {
                        return fileResult(
                                SaveStatus.CONFLICT, "The destination has an editor", target);
                    }
                    files.restore(undo.deleted, cancelled);
                }
            }
            undo.used = true;
            return fileResult(SaveStatus.SAVED, "", target, FileEffect.RESTORED, null);
        } catch (WriteFailure failure) {
            if (failure.publication() == null) throw failure;
            undo.pendingRestore = failure.publication();
            return fileResult(
                    SaveStatus.UNCERTAIN, failure.getMessage(), target, FileEffect.RESTORED, undo);
        }
    }

    private FileResult removeFile(
            FileTarget target,
            DeletionSource source,
            EditorCapture expected,
            BooleanSupplier cancelled,
            boolean offerUndo)
            throws IOException {
        final EditorCapture current;
        synchronized (this) {
            current = captureEditor(target);
            if (!Objects.equals(current, expected)) {
                return fileResult(
                        SaveStatus.STALE, "The editor changed during confirmation", target);
            }
            if (current != null) {
                final var buffer = current.buffer();
                if (buffer.saving || buffer.baseline == null) {
                    return fileResult(
                            SaveStatus.BUSY, "Wait for the pending save before deleting", target);
                }
                if (current.dirty()) {
                    return fileResult(
                            SaveStatus.CONFLICT,
                            "Save or close the unsaved editor before deleting",
                            target);
                }
                if (!ProjectSourceFileReader.sameBaseline(source.source(), buffer.baseline)) {
                    return fileResult(
                            SaveStatus.CONFLICT,
                            "The open editor no longer matches the file",
                            target);
                }
            }
        }
        final var removal = files.delete(source, cancelled);
        synchronized (this) {
            if (current != null) current.buffer().remove();
        }
        final var undo = offerUndo ? new FileReversal(this, target, source, null) : null;
        return removal == ProjectSourceFileReader.Removal.REMOVED
                ? fileResult(SaveStatus.SAVED, "", target, FileEffect.DELETED, undo)
                : fileResult(
                        SaveStatus.UNCERTAIN,
                        "The file was removed, but the result could not be verified",
                        target,
                        FileEffect.DELETED,
                        undo);
    }

    private EditorCapture captureEditor(FileTarget target) {
        final var exact = sources.get(target.sourceId());
        final var buffer =
                exact == null
                        ? sources.entrySet().stream()
                                .filter(entry ->
                                        ProjectDocuments.destinationAliasKey(entry.getKey())
                                                .equals(target.key()))
                                .map(Map.Entry::getValue)
                                .findFirst()
                                .orElse(null)
                        : exact;
        return buffer == null ? null : new EditorCapture(buffer, buffer.revision, buffer.dirty());
    }

    private synchronized boolean hasDestination(FileTarget target) {
        return captureEditor(target) != null;
    }

    private synchronized long sourceEpoch(String key) {
        return fileEpochs.getOrDefault(key, 0L);
    }

    private FileResult mutateFile(
            FileTarget target, BooleanSupplier cancelled, FileOperation operation) {
        return mutateFiles(target, null, cancelled, operation);
    }

    private FileResult mutateFiles(
            FileTarget target,
            FileTarget destination,
            BooleanSupplier cancelled,
            FileOperation operation) {
        final var keys =
                destination == null
                        ? List.of(target.key())
                        : List.of(target.key(), destination.key());
        try (var lease = automation.enterManual()) {
            final var closing = new AtomicBoolean();
            lease.onProjectClose(() -> closing.set(true));
            final BooleanSupplier invalid = () -> closing.get() || cancelled.getAsBoolean();
            synchronized (this) {
                if (admissionsClosed || disposed)
                    return fileResult(SaveStatus.STALE, "Project documents are closed", target);
                if (keys.stream().anyMatch(fileReservations::contains)) {
                    return fileResult(SaveStatus.BUSY, "The file is busy", target);
                }
                fileReservations.addAll(keys);
            }
            try {
                checkCancelled(invalid);
                final var result = operation.run(invalid);
                if (result.effect() != FileEffect.NONE) {
                    synchronized (this) {
                        keys.forEach(key -> fileEpochs.merge(key, 1L, Long::sum));
                    }
                }
                return result;
            } finally {
                synchronized (this) {
                    fileReservations.removeAll(keys);
                }
            }
        } catch (WriteFailure failure) {
            return fileResult(failure.status(), failure.getMessage(), target);
        } catch (ControlDeniedException denied) {
            return fileResult(SaveStatus.BUSY, denied.getMessage(), target);
        } catch (CancellationException failure) {
            return fileResult(SaveStatus.CANCELLED, "File operation cancelled", target);
        } catch (UnsupportedOperationException failure) {
            return fileResult(SaveStatus.UNSUPPORTED, failure.getMessage(), target);
        } catch (NoSuchFileException | ReadFailure failure) {
            return fileResult(
                    SaveStatus.CONFLICT, "The file or destination is no longer admitted", target);
        } catch (IOException | DirectoryIteratorException | SecurityException failure) {
            return fileResult(SaveStatus.FAILED, "The file operation failed", target);
        }
    }

    private static FileResult fileResult(SaveStatus status, String message, FileTarget target) {
        return fileResult(status, message, target, FileEffect.NONE, null);
    }

    private static FileResult fileResult(
            SaveStatus status,
            String message,
            FileTarget target,
            FileEffect effect,
            FileUndo undo) {
        return new FileResult(
                status,
                message,
                effect,
                target == null ? "" : target.path(),
                target == null ? "" : target.sourceId(),
                Optional.ofNullable(undo));
    }

    synchronized List<Document> languageDocuments() {
        return buffers.values().stream().map(Buffer::snapshot).toList();
    }

    DocumentHandoff handoff() {
        return new DocumentHandoff() {
            @Override
            public CompletionStage<Boolean> hasUnsavedChanges() {
                return CompletableFuture.completedFuture(unsavedChanges());
            }

            @Override
            public CompletionStage<Void> saveAll() {
                return CompletableFuture.failedFuture(
                        new IllegalStateException("Explicit save-and-grant is required"));
            }

            @Override
            public CompletionStage<Void> saveAll(BooleanSupplier cancelled) {
                return saveForHandoff(cancelled);
            }

            @Override
            public CompletionStage<Void> refreshFromDisk() {
                return refreshAfterHandoff();
            }

            @Override
            public void close() {
                admissionsClosed = true;
            }
        };
    }

    private synchronized boolean unsavedChanges() {
        return buffers.values().stream().anyMatch(Buffer::dirty);
    }

    private CompletionStage<Void> saveForHandoff(BooleanSupplier cancelled) {
        return runOnWorker(
                "Save project documents",
                () -> {
                    final List<HandoffSave> saves;
                    synchronized (this) {
                        saves =
                                buffers.values().stream()
                                        .filter(Buffer::dirty)
                                        .map(buffer -> new HandoffSave(buffer, buffer.snapshot()))
                                        .toList();
                    }
                    if (saves.stream().anyMatch(save -> !save.document().bound())) {
                        throw new IllegalStateException(
                                "Save unnamed documents to a destination before granting control");
                    }
                    for (final var save : saves) {
                        checkCancelled(cancelled);
                        final var document = save.document();
                        final var saved = save.buffer().persist(document.revision(), cancelled);
                        if (!saved.success())
                            throw new IllegalStateException(
                                    document.path() + ": " + saved.message());
                    }
                    return null;
                });
    }

    private CompletionStage<Void> refreshAfterHandoff() {
        final var opened = openBuffers();
        if (opened.isEmpty()) return CompletableFuture.completedFuture(null);
        return runOnWorker(
                "Refresh project documents",
                () -> {
                    for (final var buffer : opened) buffer.refresh();
                    return null;
                });
    }

    private <T> CompletionStage<T> runOnWorker(String label, Callable<T> operation) {
        try {
            final var handle = operations.submit(label, operation);
            return handle.termination().thenCompose(ignored -> handle.completion());
        } catch (RuntimeException failure) {
            return CompletableFuture.failedFuture(failure);
        }
    }

    // DefaultProjectSession disposes only after the actual project close succeeds.
    void dispose() {
        recovery.shutdown();
        synchronized (this) {
            disposed = true;
            buffers.clear();
            sources.clear();
            firstDestinations.clear();
            fileReservations.clear();
            fileEpochs.clear();
        }
    }

    private synchronized List<Buffer> openBuffers() {
        return List.copyOf(buffers.values());
    }

    private int nextRevision() {
        lastRevision = Math.incrementExact(lastRevision);
        return lastRevision;
    }

    private static boolean editable(Snapshot snapshot) {
        return snapshot.origin() == Origin.PROJECT
                && snapshot.format().lineEndings() != LineEndings.MIXED;
    }

    private static String normalize(String value) {
        return value.replace("\r\n", "\n").replace('\r', '\n');
    }

    private static void checkCancelled(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted())
            throw new CancellationException();
    }

    private static SaveResult result(SaveStatus status, String message) {
        return new SaveResult(status, message);
    }

    private record CheckpointCapture(Recovery owner, DocumentCheckpoint frame, long startedAt)
            implements ProjectDocumentRecovery.Capture {
        @Override
        public long generation() {
            return frame.generation();
        }
    }

    private record RestoreCandidate(
            Tab tab,
            DocumentCheckpoint.Draft draft,
            LocalSource local,
            String base,
            DocumentCheckpoint.Origin conflictOrigin,
            Conflict conflict) {}

    private record CleanView(CodeDocumentRef source, String sha256) {}

    private final class Recovery implements ProjectDocumentRecovery {
        private final ProjectSourceFileReader.Root anchor;
        private final PrivateDocumentJournal.Fault fault;
        private final Object writer = new Object();
        private PrivateDocumentJournal journal;
        private volatile boolean started;
        private boolean stopped;
        private long sequence;
        private long rejectedThrough;
        private long pendingSince;
        private Map<String, CleanView> durableCleanViews = Map.of();
        private Layout latestLayout = new Layout(List.of(), null);
        private Status current = new Status(State.IDLE, 0, 0, 0);

        Recovery(PrivateDocumentJournal.Fault fault) {
            this.fault = fault;
            this.anchor = files.rootAnchor().orElse(null);
        }

        boolean hasStarted() {
            return started;
        }

        @Override
        public Startup restore() {
            synchronized (writer) {
                if (started || stopped)
                    throw new IllegalStateException("Recovery was already initialized");
                try {
                    if (anchor == null) return new Startup(null, Map.of(), Map.of(), degraded());
                    journal = new PrivateDocumentJournal(anchor, fault);
                    final var content = journal.read(DocumentCheckpoint.MAX_BYTES);
                    if (content == null) return new Startup(null, Map.of(), Map.of(), status());
                    final var frame = DocumentCheckpoint.decode(content, journal.identity());
                    final var candidates = new ArrayList<RestoreCandidate>();
                    final var validatedTabs = new ArrayList<Tab>();
                    for (final var tab : frame.layout().tabs()) {
                        final var draft = frame.drafts().get(tab.id());
                        if (draft != null) candidates.add(review(tab, draft));
                        validatedTabs.add(
                                draft == null
                                        ? new Tab(
                                                tab.id(),
                                                tab.source(),
                                                0,
                                                tab.pinned(),
                                                tab.caret(),
                                                tab.anchor(),
                                                tab.scrollX(),
                                                tab.scrollY())
                                        : tab);
                    }
                    synchronized (DefaultProjectDocuments.this) {
                        if (disposed || admissionsClosed || !buffers.isEmpty())
                            throw new IllegalStateException();
                        latestLayout = new Layout(validatedTabs, frame.layout().activeId());
                        final var opened = restoreEditors(candidates);
                        sequence = frame.generation();
                        rememberCleanViews(frame);
                        current = new Status(State.DURABLE, sequence, sequence, 0);
                        return new Startup(latestLayout, opened, frame.cleanHashes(), current);
                    }
                } catch (IOException
                        | DirectoryIteratorException
                        | SecurityException
                        | IllegalStateException
                        | UnsupportedOperationException failure) {
                    closeJournal();
                    return new Startup(null, Map.of(), Map.of(), degraded());
                } finally {
                    started = true;
                }
            }
        }

        private Map<String, Editor> restoreEditors(List<RestoreCandidate> candidates) {
            final var restored = new LinkedHashMap<String, Editor>();
            final var replacements = new LinkedHashMap<String, Tab>();
            final var aliases = new HashSet<String>();
            for (final var candidate : candidates) {
                final var local = candidate.local();
                if (local != null
                        && !aliases.add(
                                ProjectDocuments.destinationAliasKey(local.snapshot().id()))) {
                    throw new IllegalStateException("Conflicting recovered source identities");
                }
            }
            for (final var candidate : candidates) {
                final var tab = candidate.tab();
                final var draft = candidate.draft();
                final var local = candidate.local();
                final var id =
                        candidate.conflict() == null || draft.detached()
                                ? tab.id()
                                : "recovery:"
                                        + UUID.nameUUIDFromBytes(
                                                tab.id()
                                                        .getBytes(
                                                                java.nio.charset.StandardCharsets
                                                                        .UTF_8));
                final var ref =
                        local == null
                                ? null
                                : tab.source() == null
                                                || draft.publication() != null
                                                        && draft.publication().relocates()
                                                        && local.snapshot()
                                                                .path()
                                                                .equals(draft.publication().path())
                                        ? new CodeDocumentRef(
                                                CodeDocumentRef.Kind.FILE, local.snapshot().path())
                                        : tab.source();
                final var editor =
                        new Buffer(
                                id,
                                draft,
                                local,
                                candidate.base(),
                                candidate.conflictOrigin(),
                                candidate.conflict(),
                                ref);
                lastRevision = Math.max(lastRevision, draft.revision());
                buffers.put(id, editor);
                if (local != null) sources.put(local.snapshot().id(), editor);
                restored.put(id, editor);
                replacements.put(
                        tab.id(),
                        new Tab(
                                id,
                                ref,
                                editor.revision,
                                tab.pinned(),
                                tab.caret(),
                                tab.anchor(),
                                tab.scrollX(),
                                tab.scrollY()));
            }
            final var active = replacements.get(latestLayout.activeId());
            latestLayout =
                    new Layout(
                            latestLayout.tabs().stream()
                                    .map(tab -> replacements.getOrDefault(tab.id(), tab))
                                    .toList(),
                            active == null ? latestLayout.activeId() : active.id());
            return restored;
        }

        private RestoreCandidate review(Tab tab, DocumentCheckpoint.Draft draft) {
            final var origin = draft.origin();
            final var pending = draft.publication();
            if (origin == null && pending == null)
                return new RestoreCandidate(tab, draft, null, null, null, null);
            if (pending != null && pending.relocates()) {
                final var relocated = observePublishedRelocation(origin, pending);
                if (relocated != null)
                    return new RestoreCandidate(tab, draft, relocated, pending.text(), null, null);
                if (draft.detached() || pending.published() || !unexecutedRelocation(pending)) {
                    final var prior =
                            reader.read(
                                    new ProjectSourceReader.FileEntry(origin.path()),
                                    () -> admissionsClosed);
                    final var conflict =
                            new Conflict(
                                    origin.path(),
                                    origin.baseText(),
                                    prior instanceof Snapshot disk
                                            ? Optional.of(normalize(disk.text()))
                                            : Optional.empty());
                    return new RestoreCandidate(tab, draft, null, null, origin, conflict);
                }
            }
            if (draft.detached()
                    && pending != null
                    && !ProjectDocuments.destinationAliasKey(origin.path())
                            .equals(ProjectDocuments.destinationAliasKey(pending.path()))) {
                final var copied = observePublishedCopy(pending);
                if (copied != null)
                    return new RestoreCandidate(tab, draft, copied, pending.text(), null, null);
            }
            final var path = origin == null ? pending.path() : origin.path();
            final var expectedId = origin == null ? pending.sourceId() : origin.sourceId();
            final var request = new ProjectSourceReader.FileEntry(path);
            final var read = reader.read(request, () -> admissionsClosed);
            final Snapshot disk =
                    read instanceof Snapshot source && source.origin() == Origin.PROJECT
                            ? source
                            : null;
            final var ref = tab.source();
            final boolean sameRef =
                    ref == null
                            || ref.kind() == CodeDocumentRef.Kind.FILE
                            || reader.read(
                                                    new ProjectSourceReader.SolutionSource(
                                                            ref.value()),
                                                    () -> admissionsClosed)
                                            instanceof Snapshot selected
                                    && selected.equals(disk);
            if (!draft.detached()
                    && sameRef
                    && disk != null
                    && editable(disk)
                    && path.equals(disk.path())
                    && expectedId.equals(disk.id())) {
                try {
                    final var local =
                            files.observeForEdit(path, disk.languageId(), () -> admissionsClosed);
                    final var identity = DocumentCheckpoint.Identity.of(local);
                    if (disk.equals(local.snapshot())) {
                        if (pending != null
                                && path.equals(pending.path())
                                && expectedId.equals(pending.sourceId())
                                && identity.equals(pending.identity())
                                && normalize(disk.text()).equals(pending.text())) {
                            final var publication = publicationAt(local);
                            final var confirmed =
                                    origin == null
                                            ? files.reconcileCreated(
                                                    path,
                                                    disk.languageId(),
                                                    publication,
                                                    () -> admissionsClosed)
                                            : files.reconcileWritten(
                                                    local, publication, () -> admissionsClosed);
                            return new RestoreCandidate(
                                    tab, draft, confirmed, pending.text(), null, null);
                        }
                        if (origin != null
                                && disk.languageId().equals(origin.language())
                                && disk.format().equals(origin.format())
                                && identity.equals(origin.identity())
                                && normalize(disk.text()).equals(origin.baseText())) {
                            return new RestoreCandidate(
                                    tab, draft, local, origin.baseText(), null, null);
                        }
                    }
                } catch (IOException
                        | DirectoryIteratorException
                        | SecurityException
                        | UnsupportedOperationException
                        | java.io.UncheckedIOException unavailable) {
                    // The disk may still be useful for inspection but cannot supply a save
                    // baseline.
                }
            }
            final var original =
                    origin == null
                            ? new DocumentCheckpoint.Origin(
                                    path,
                                    expectedId,
                                    disk == null ? "text" : disk.languageId(),
                                    new Format(
                                            false,
                                            LineEndings.NONE,
                                            false,
                                            pending.identity().sha256(),
                                            0),
                                    pending.identity(),
                                    "")
                            : origin;
            final var conflict =
                    new Conflict(
                            path,
                            original.baseText(),
                            Optional.ofNullable(disk).map(snapshot -> normalize(snapshot.text())));
            return new RestoreCandidate(tab, draft, null, null, original, conflict);
        }

        private boolean unexecutedRelocation(DocumentCheckpoint.Pending pending) {
            try {
                final var unused = files.prepareDestination(pending.path(), () -> admissionsClosed);
                return pending.sourceId().equals(unused.id())
                        && pending.identity()
                                .directories()
                                .equals(
                                        unused.directoryKeys().stream()
                                                .map(Object::toString)
                                                .toList());
            } catch (IOException
                    | DirectoryIteratorException
                    | SecurityException
                    | UnsupportedOperationException failure) {
                return false;
            }
        }

        private LocalSource observePublishedRelocation(
                DocumentCheckpoint.Origin origin, DocumentCheckpoint.Pending pending) {
            if (pending.kind() == DocumentCheckpoint.PendingKind.BOUND_COPY)
                return observePublishedCopy(pending);
            if (!origin.identity().fileKey().equals(pending.identity().fileKey())
                    || !origin.identity().sha256().equals(pending.identity().sha256())) return null;
            final var request = new ProjectSourceReader.FileEntry(pending.path());
            if (!(reader.read(request, () -> admissionsClosed) instanceof Snapshot disk)
                    || !editable(disk)
                    || !disk.path().equals(pending.path())
                    || !disk.id().equals(pending.sourceId())) return null;
            try {
                final var observed =
                        files.observeForEdit(
                                pending.path(), disk.languageId(), () -> admissionsClosed);
                if (!disk.equals(observed.snapshot())
                        || !pending.identity().equals(DocumentCheckpoint.Identity.of(observed))
                        || !pending.text().equals(normalize(disk.text()))) return null;
                return files.reconcileMoved(
                        origin.path(),
                        origin.identity().directories(),
                        pending.path(),
                        disk.languageId(),
                        publicationAt(observed),
                        () -> admissionsClosed);
            } catch (IOException
                    | DirectoryIteratorException
                    | SecurityException
                    | UnsupportedOperationException failure) {
                return null;
            }
        }

        private LocalSource observePublishedCopy(DocumentCheckpoint.Pending pending) {
            final var request = new ProjectSourceReader.FileEntry(pending.path());
            if (!(reader.read(request, () -> admissionsClosed) instanceof Snapshot disk)
                    || !editable(disk)
                    || !disk.path().equals(pending.path())
                    || !disk.id().equals(pending.sourceId())) {
                return null;
            }
            try {
                final var local =
                        files.observeForEdit(
                                pending.path(), disk.languageId(), () -> admissionsClosed);
                return disk.equals(local.snapshot())
                                && pending.identity().equals(DocumentCheckpoint.Identity.of(local))
                                && pending.text().equals(normalize(disk.text()))
                        ? files.reconcileCreated(
                                pending.path(),
                                disk.languageId(),
                                publicationAt(local),
                                () -> admissionsClosed)
                        : null;
            } catch (IOException
                    | DirectoryIteratorException
                    | SecurityException
                    | UnsupportedOperationException
                    | java.io.UncheckedIOException unavailable) {
                return null;
            }
        }

        private static Publication publicationAt(LocalSource local) {
            return new Publication(
                    local.fileKey(), local.snapshot().format().sha256(), local.directoryKeys());
        }

        private void rememberCleanViews(DocumentCheckpoint frame) {
            final var views = new LinkedHashMap<String, CleanView>();
            for (final var tab : frame.layout().tabs()) {
                final var hash = frame.cleanHashes().get(tab.id());
                if (hash != null) views.put(tab.id(), new CleanView(tab.source(), hash));
            }
            durableCleanViews = Map.copyOf(views);
        }

        @Override
        public Capture capture(Layout layout) {
            synchronized (DefaultProjectDocuments.this) {
                return captureFrame(layout, Set.of());
            }
        }

        private CheckpointCapture captureFrame(Layout layout, Set<String> retiring) {
            if (!started || stopped || disposed || admissionsClosed) {
                throw new IllegalStateException("Document recovery is closed or still loading");
            }
            final var drafts = new LinkedHashMap<String, DocumentCheckpoint.Draft>();
            final var cleanHashes = new LinkedHashMap<String, String>();
            for (final var tab : layout.tabs()) {
                final var buffer = buffers.get(tab.id());
                if (buffer == null || retiring.contains(tab.id())) {
                    if (tab.source() == null
                            || retiring.contains(tab.id()) && tab.revision() != 0) {
                        throw new IllegalStateException("Editor no longer matches the tabs");
                    }
                    final var clean = durableCleanViews.get(tab.id());
                    if (buffer == null && clean != null && clean.source().equals(tab.source())) {
                        cleanHashes.put(tab.id(), clean.sha256());
                    }
                    continue;
                }
                if (buffer.discarding
                        || buffer.revision != tab.revision()
                        || !sourceMatches(tab.source(), buffer)) {
                    throw new IllegalStateException("Editor no longer matches the tabs");
                }
                if (buffer.dirty()) {
                    drafts.put(tab.id(), buffer.checkpoint());
                } else if (buffer.baseline != null) {
                    cleanHashes.put(tab.id(), buffer.baseline.snapshot().format().sha256());
                }
            }
            if (buffers.values().stream()
                    .anyMatch(buffer ->
                            buffer.dirty()
                                    && !retiring.contains(buffer.id)
                                    && !drafts.containsKey(buffer.id))) {
                throw new IllegalStateException("An unsaved editor is missing from the tabs");
            }
            try {
                DocumentCheckpoint.validate(layout, drafts, cleanHashes);
            } catch (IOException invalid) {
                throw new IllegalStateException(
                        "The tab layout does not match the editor revisions");
            }
            final long now = System.nanoTime();
            if (current.state() != State.PENDING) pendingSince = now;
            sequence = Math.incrementExact(sequence);
            if (retiring.isEmpty()) latestLayout = layout;
            current =
                    new Status(
                            current.state() == State.DEGRADED ? State.DEGRADED : State.PENDING,
                            sequence,
                            current.durableGeneration(),
                            0);
            return new CheckpointCapture(
                    this, new DocumentCheckpoint(sequence, layout, drafts, cleanHashes), now);
        }

        /**
         * Rebuilds the journal frame from live editor identities at a source publication boundary.
         */
        boolean persistSourceOperation(Buffer affected) {
            synchronized (writer) {
                final CheckpointCapture capture;
                synchronized (DefaultProjectDocuments.this) {
                    if (!started || stopped || journal == null || !affected.live()) return false;
                    final var tabs = new LinkedHashMap<String, Tab>();
                    for (final var tab : latestLayout.tabs()) {
                        final var buffer = buffers.get(tab.id());
                        if (buffer != null) tabs.put(tab.id(), recoveryTab(buffer, tab));
                        else if (tab.source() != null) tabs.put(tab.id(), tab);
                    }
                    for (final var buffer : buffers.values()) {
                        if (buffer.dirty() || buffer == affected) {
                            tabs.computeIfAbsent(buffer.id, ignored -> recoveryTab(buffer, null));
                        }
                    }
                    final var active = latestLayout.activeId();
                    try {
                        capture =
                                captureFrame(
                                        new Layout(
                                                List.copyOf(tabs.values()),
                                                tabs.containsKey(active) ? active : affected.id),
                                        Set.of());
                    } catch (IllegalStateException unavailable) {
                        return false;
                    }
                }
                final var receipt = write(capture);
                return receipt.state() == State.DURABLE
                        && receipt.durableGeneration() == capture.generation();
            }
        }

        private Tab recoveryTab(Buffer buffer, Tab previous) {
            final CodeDocumentRef source;
            if (buffer.baseline == null) source = null;
            else if (buffer.request instanceof ProjectSourceReader.SolutionSource reference) {
                source = new CodeDocumentRef(CodeDocumentRef.Kind.SOLUTION, reference.sourceId());
            } else source = new CodeDocumentRef(CodeDocumentRef.Kind.FILE, buffer.path);
            final int length = buffer.text.length();
            return new Tab(
                    buffer.id,
                    source,
                    buffer.revision,
                    previous != null && previous.pinned(),
                    previous == null ? 0 : Math.min(length, previous.caret()),
                    previous == null ? 0 : Math.min(length, previous.anchor()),
                    previous == null ? 0 : previous.scrollX(),
                    previous == null ? 0 : previous.scrollY());
        }

        private boolean sourceMatches(CodeDocumentRef source, Buffer buffer) {
            if (buffer.baseline == null) return source == null;
            if (source == null) return false;
            return switch (source.kind()) {
                case FILE -> source.value().equals(buffer.path);
                case SOLUTION ->
                        buffer.request instanceof ProjectSourceReader.SolutionSource selected
                                ? selected.sourceId().equals(source.value())
                                : source.value().equals(buffer.baseline.snapshot().id());
                case INSTALLED -> false;
            };
        }

        @Override
        public Status publish(Capture supplied) {
            if (!(supplied instanceof CheckpointCapture capture) || capture.owner() != this) {
                throw new IllegalArgumentException("Invalid document recovery capture");
            }
            synchronized (writer) {
                synchronized (DefaultProjectDocuments.this) {
                    if (capture.generation()
                                    <= Math.max(rejectedThrough, current.durableGeneration())
                            || capture.generation() < sequence) return status();
                }
                return write(capture);
            }
        }

        @Override
        public Status discard(Layout afterClose, Map<String, Integer> revisions) {
            synchronized (writer) {
                try (var lease = automation.enterManual()) {
                    final CheckpointCapture capture;
                    final var retiring = new ArrayList<Buffer>();
                    synchronized (DefaultProjectDocuments.this) {
                        for (final var selected : revisions.entrySet()) {
                            final var buffer = buffers.get(selected.getKey());
                            if (buffer == null
                                    || !buffer.dirty()
                                    || !buffer.canClose(selected.getValue())) {
                                return degraded();
                            }
                            retiring.add(buffer);
                        }
                        try {
                            capture = captureFrame(afterClose, revisions.keySet());
                        } catch (IllegalStateException changed) {
                            return degraded();
                        }
                        rejectedThrough = capture.generation();
                        retiring.forEach(buffer -> buffer.discarding = true);
                    }
                    boolean confirmed = false;
                    try {
                        final var receipt = write(capture);
                        confirmed = receipt.state() == State.DURABLE;
                        return receipt;
                    } finally {
                        synchronized (DefaultProjectDocuments.this) {
                            for (final var buffer : retiring) {
                                buffer.discarding = false;
                                if (confirmed) buffer.remove();
                            }
                        }
                    }
                } catch (ControlDeniedException denied) {
                    return degraded();
                }
            }
        }

        boolean discardEditor(String id, int revision) {
            synchronized (writer) {
                final Layout afterClose;
                synchronized (DefaultProjectDocuments.this) {
                    afterClose =
                            new Layout(
                                    latestLayout.tabs().stream()
                                            .filter(tab -> !id.equals(tab.id()))
                                            .toList(),
                                    id.equals(latestLayout.activeId())
                                            ? null
                                            : latestLayout.activeId());
                }
                return discard(afterClose, Map.of(id, revision)).state() == State.DURABLE;
            }
        }

        private Status write(CheckpointCapture capture) {
            if (journal == null || stopped) return degraded();
            try {
                journal.publish(capture.frame().encode(journal.identity()));
                synchronized (DefaultProjectDocuments.this) {
                    rememberCleanViews(capture.frame());
                    if (sequence == capture.generation()) latestLayout = capture.frame().layout();
                    final var receipt =
                            new Status(
                                    State.DURABLE,
                                    capture.generation(),
                                    capture.generation(),
                                    System.nanoTime() - capture.startedAt());
                    current =
                            sequence == capture.generation()
                                    ? receipt
                                    : new Status(State.PENDING, sequence, capture.generation(), 0);
                    return receipt;
                }
            } catch (IOException
                    | DirectoryIteratorException
                    | SecurityException
                    | UnsupportedOperationException unavailable) {
                return degraded();
            }
        }

        private Status degraded() {
            synchronized (DefaultProjectDocuments.this) {
                current = new Status(State.DEGRADED, sequence, current.durableGeneration(), 0);
                return current;
            }
        }

        @Override
        public Status status() {
            synchronized (DefaultProjectDocuments.this) {
                return current.state() == State.PENDING
                        ? new Status(
                                State.PENDING,
                                sequence,
                                current.durableGeneration(),
                                System.nanoTime() - pendingSince)
                        : current;
            }
        }

        void shutdown() {
            synchronized (writer) {
                synchronized (DefaultProjectDocuments.this) {
                    stopped = true;
                }
                closeJournal();
            }
        }

        private void closeJournal() {
            if (journal != null) {
                try {
                    journal.close();
                } catch (IOException unavailable) {
                    degraded();
                } finally {
                    journal = null;
                }
            }
        }
    }

    private final class Buffer implements Editor {
        private UUID binding = UUID.randomUUID();
        private Request request;
        private final String id;
        private String path;
        private String language;
        private LocalSource baseline;
        private Format format;
        private String savedText;
        private String text;
        private int revision;
        private boolean saving;
        private boolean discarding;
        private DocumentCheckpoint.Origin detachedOrigin;
        private DocumentCheckpoint.Pending detachedPublication;
        private Conflict recoveryConflict;
        private int reviewedRevision;
        private PendingPublication uncertain;
        private PendingFirst firstPublication;
        private DocumentCheckpoint.Pending relocationIntent;
        private PendingCopy pendingCopy;
        private String firstDestinationKey;

        Buffer() {
            id = "draft:" + UUID.randomUUID();
            language = "text";
            text = "";
            revision = nextRevision();
        }

        Buffer(Admission admission, String id) {
            request = admission.request;
            baseline = admission.source;
            final var snapshot = baseline.snapshot();
            this.id = id;
            path = snapshot.path();
            language = snapshot.languageId();
            format = snapshot.format();
            savedText = text = normalize(snapshot.text());
            revision = nextRevision();
        }

        Buffer(
                String id,
                DocumentCheckpoint.Draft draft,
                LocalSource restored,
                String base,
                DocumentCheckpoint.Origin detachedOrigin,
                Conflict conflict,
                CodeDocumentRef ref) {
            this.id = id;
            this.text = draft.text();
            this.revision = draft.revision();
            this.detachedOrigin = detachedOrigin;
            this.detachedPublication = conflict == null ? null : draft.publication();
            this.recoveryConflict = conflict;
            if (restored == null) {
                this.language = detachedOrigin == null ? "text" : detachedOrigin.language();
            } else {
                this.baseline = restored;
                final var source = restored.snapshot();
                this.path = source.path();
                this.language = source.languageId();
                this.format = source.format();
                this.request =
                        ref != null && ref.kind() == CodeDocumentRef.Kind.SOLUTION
                                ? new ProjectSourceReader.SolutionSource(ref.value())
                                : new ProjectSourceReader.FileEntry(path);
                this.savedText = base;
            }
        }

        @Override
        public Optional<Conflict> recoveryConflict() {
            synchronized (DefaultProjectDocuments.this) {
                return Optional.ofNullable(recoveryConflict);
            }
        }

        @Override
        public boolean reviewRecoveryConflict(int expectedRevision) {
            synchronized (DefaultProjectDocuments.this) {
                if (!live()
                        || discarding
                        || recoveryConflict == null
                        || revision != expectedRevision) {
                    return false;
                }
                reviewedRevision = revision;
                return true;
            }
        }

        DocumentCheckpoint.Draft checkpoint() {
            final DocumentCheckpoint.Origin origin;
            final DocumentCheckpoint.Pending publication;
            if (baseline == null) {
                origin = detachedOrigin;
                publication =
                        firstPublication == null
                                ? detachedPublication
                                : new DocumentCheckpoint.Pending(
                                        firstPublication.path(),
                                        firstPublication.sourceId(),
                                        DocumentCheckpoint.Identity.of(
                                                firstPublication.publication()),
                                        firstPublication.text(),
                                        firstPublication.revision());
            } else {
                origin =
                        new DocumentCheckpoint.Origin(
                                path,
                                baseline.snapshot().id(),
                                language,
                                baseline.snapshot().format(),
                                DocumentCheckpoint.Identity.of(baseline),
                                savedText);
                publication =
                        relocationIntent != null
                                ? relocationIntent
                                : uncertain == null
                                        ? null
                                        : new DocumentCheckpoint.Pending(
                                                path,
                                                baseline.snapshot().id(),
                                                DocumentCheckpoint.Identity.of(
                                                        uncertain.publication()),
                                                uncertain.text(),
                                                uncertain.revision());
            }
            return new DocumentCheckpoint.Draft(
                    text, revision, origin, publication, detachedOrigin != null);
        }

        private boolean live() {
            return !disposed && buffers.get(id) == this;
        }

        private boolean dirty() {
            return baseline == null
                    || uncertain != null
                    || relocationIntent != null
                    || !savedText.equals(text);
        }

        private boolean fileReserved() {
            return baseline != null
                    && fileReservations.contains(
                            ProjectDocuments.destinationAliasKey(baseline.snapshot().id()));
        }

        @Override
        public Document snapshot() {
            synchronized (DefaultProjectDocuments.this) {
                return new Document(
                        id,
                        path,
                        language,
                        binding,
                        revision,
                        text,
                        dirty(),
                        live(),
                        baseline == null ? null : baseline.snapshot().id());
            }
        }

        @Override
        public Document replace(int expectedRevision, int start, int end, String inserted) {
            Objects.requireNonNull(inserted, "inserted");
            if (inserted.indexOf('\r') >= 0)
                throw new IllegalArgumentException("Editor text must use LF");
            try (var lease = automation.enterManual()) {
                synchronized (DefaultProjectDocuments.this) {
                    if (!live() || discarding || revision != expectedRevision || fileReserved()) {
                        throw new IllegalStateException("Editor revision is no longer available");
                    }
                    Objects.checkFromToIndex(start, end, text.length());
                    final var updated = text.substring(0, start) + inserted + text.substring(end);
                    if (!text.equals(updated)) {
                        revision = nextRevision();
                        text = updated;
                    }
                    return snapshot();
                }
            }
        }

        @Override
        public SaveResult save(int expectedRevision, BooleanSupplier cancelled) {
            try (var lease = automation.enterManual()) {
                final var closing = new AtomicBoolean();
                lease.onProjectClose(() -> closing.set(true));
                final BooleanSupplier invalid = () -> closing.get() || cancelled.getAsBoolean();
                final var pending = pendingDestination();
                return pending.isPresent()
                        ? persistSaveAs(expectedRevision, pending.orElseThrow(), invalid)
                        : persist(expectedRevision, invalid);
            } catch (ControlDeniedException denied) {
                return result(SaveStatus.BUSY, denied.getMessage());
            }
        }

        @Override
        public SaveResult saveAs(
                int expectedRevision, String relativePath, BooleanSupplier cancelled) {
            Objects.requireNonNull(relativePath, "relativePath");
            try (var lease = automation.enterManual()) {
                final var closing = new AtomicBoolean();
                lease.onProjectClose(() -> closing.set(true));
                return persistSaveAs(
                        expectedRevision,
                        relativePath,
                        () -> closing.get() || cancelled.getAsBoolean());
            } catch (ControlDeniedException denied) {
                return result(SaveStatus.BUSY, denied.getMessage());
            }
        }

        @Override
        public Optional<String> pendingDestination() {
            synchronized (DefaultProjectDocuments.this) {
                return pendingCopy == null
                        ? Optional.ofNullable(firstPublication).map(PendingFirst::path)
                        : Optional.of(pendingCopy.target().path());
            }
        }

        private SaveResult persistSaveAs(
                int expectedRevision, String destination, BooleanSupplier cancelled) {
            return snapshot().bound()
                    ? persistBoundCopy(expectedRevision, destination, cancelled)
                    : persistFirst(expectedRevision, destination, cancelled);
        }

        private SaveResult persistBoundCopy(
                int expectedRevision, String destination, BooleanSupplier cancelled) {
            final FileTarget target;
            try {
                target = new FileTarget(destination, files.newSourceId(destination));
            } catch (IOException | InvalidPathException | SecurityException failure) {
                return result(SaveStatus.CONFLICT, "Choose an editable project destination");
            }
            final LocalSource original;
            final String draft;
            final PendingCopy previous;
            synchronized (DefaultProjectDocuments.this) {
                if (!live() || discarding || revision != expectedRevision || baseline == null) {
                    return result(SaveStatus.STALE, "Editor revision is no longer available");
                }
                if (saving || fileReserved() || fileReservations.contains(target.key())) {
                    return result(SaveStatus.BUSY, "Wait for the pending file operation");
                }
                if (uncertain != null)
                    return result(SaveStatus.UNCERTAIN, "Verify the pending save first");
                original = baseline;
                previous = pendingCopy;
                if (previous != null && !previous.target().equals(target)) {
                    return result(
                            SaveStatus.UNCERTAIN,
                            "Reconcile the previous copy before choosing another destination");
                }
                if (ProjectDocuments.destinationAliasKey(original.snapshot().id())
                                .equals(target.key())
                        || previous == null && hasDestination(target)) {
                    return result(
                            SaveStatus.CONFLICT,
                            "The destination already has an editor or aliases the source");
                }
                sources.put(target.sourceId(), this);
                firstDestinations.put(target.key(), this);
                saving = true;
                draft = text;
            }
            try {
                checkCancelled(cancelled);
                if (previous == null) {
                    final var vacant = files.prepareDestination(destination, cancelled);
                    verifyCopyOrigin(original, cancelled);
                    final var published =
                            files.copy(
                                    vacant,
                                    draft,
                                    original.snapshot().format(),
                                    publication -> {
                                        setRelocationIntent(
                                                this,
                                                target,
                                                publication,
                                                draft,
                                                expectedRevision,
                                                DocumentCheckpoint.PendingKind.BOUND_COPY);
                                        verifyCopyOrigin(original, cancelled);
                                    },
                                    cancelled);
                    rememberCopy(
                            target, Recovery.publicationAt(published), draft, expectedRevision);
                }
                return bindCopy(previous != null, cancelled);
            } catch (WriteFailure failure) {
                if (previous == null && failure.publication() != null) {
                    rememberCopy(target, failure.publication(), draft, expectedRevision);
                }
                return pendingCopy == null
                        ? result(failure.status(), failure.getMessage())
                        : firstUncertain();
            } catch (CancellationException failure) {
                return pendingCopy == null
                        ? result(SaveStatus.CANCELLED, "Save As cancelled")
                        : firstUncertain();
            } catch (IOException
                    | DirectoryIteratorException
                    | SecurityException
                    | UnsupportedOperationException failure) {
                return pendingCopy == null
                        ? result(
                                failure instanceof ReadFailure
                                                || failure instanceof NoSuchFileException
                                                || failure instanceof CopyOriginChanged
                                        ? SaveStatus.CONFLICT
                                        : SaveStatus.FAILED,
                                "The copy could not be published safely")
                        : firstUncertain();
            } finally {
                final boolean verified;
                synchronized (DefaultProjectDocuments.this) {
                    saving = false;
                    verified = baseline != original;
                    if (pendingCopy == null) {
                        firstDestinations.remove(target.key(), this);
                        if (!verified) sources.remove(target.sourceId(), this);
                    }
                }
                if (verified || pendingCopy != null) recovery.persistSourceOperation(this);
                else clearRelocationIntent(this);
            }
        }

        private void verifyCopyOrigin(LocalSource original, BooleanSupplier cancelled)
                throws IOException {
            final var snapshot = original.snapshot();
            if (!snapshot.equals(reader.read(request, cancelled))
                    || !ProjectSourceFileReader.sameBaseline(
                            original,
                            files.observeForEdit(
                                    snapshot.path(), snapshot.languageId(), cancelled))) {
                throw new CopyOriginChanged();
            }
        }

        private void rememberCopy(
                FileTarget target, Publication publication, String draft, int savedRevision) {
            synchronized (DefaultProjectDocuments.this) {
                markRelocationPublished();
                pendingCopy = new PendingCopy(target, publication, draft, savedRevision);
            }
        }

        private SaveResult bindCopy(boolean reconcile, BooleanSupplier cancelled)
                throws IOException {
            final var pending = pendingCopy;
            final var selected = new ProjectSourceReader.FileEntry(pending.target().path());
            if (!(reader.read(selected, cancelled) instanceof Snapshot observed)
                    || !editable(observed)
                    || !pending.target().sourceId().equals(observed.id())) return firstUncertain();
            if (reconcile)
                files.reconcileCreated(
                        observed.path(), observed.languageId(), pending.publication(), cancelled);
            final var local =
                    files.observeForEdit(observed.path(), observed.languageId(), cancelled);
            if (!pending.publication().matches(local) || !observed.equals(local.snapshot()))
                return firstUncertain();
            synchronized (DefaultProjectDocuments.this) {
                if (!live() || sources.get(observed.id()) != this) return firstUncertain();
                rebindMoved(selected, local);
                savedText = pending.text();
                pendingCopy = null;
                return new SaveResult(
                        SaveStatus.SAVED,
                        "",
                        Optional.of(
                                new Receipt(
                                        id,
                                        path,
                                        binding,
                                        pending.revision(),
                                        observed.format().sha256())),
                        Optional.of(observed));
            }
        }

        private SaveResult persistFirst(
                int expectedRevision, String destination, BooleanSupplier cancelled) {
            final String sourceId;
            try {
                sourceId = files.newSourceId(destination);
            } catch (ReadFailure | InvalidPathException failure) {
                return result(
                        SaveStatus.CONFLICT, "The destination is outside editable project sources");
            } catch (IOException failure) {
                return result(SaveStatus.FAILED, "The destination could not be resolved");
            }
            final String draft;
            final PendingFirst previous;
            final var destinationKey = ProjectDocuments.destinationAliasKey(sourceId);
            synchronized (DefaultProjectDocuments.this) {
                if (!live() || discarding || revision != expectedRevision) {
                    return result(SaveStatus.STALE, "Editor revision is no longer available");
                }
                if (saving) return result(SaveStatus.BUSY, "Another save is still running");
                if (fileReservations.contains(destinationKey))
                    return result(SaveStatus.BUSY, "The file is busy");
                if (baseline != null)
                    return result(SaveStatus.UNSUPPORTED, "The document already has a destination");
                if (detachedOrigin != null
                        && (reviewedRevision != revision
                                || ProjectDocuments.destinationAliasKey(detachedOrigin.path())
                                        .equals(
                                                ProjectDocuments.destinationAliasKey(
                                                        destination)))) {
                    return result(
                            SaveStatus.CONFLICT,
                            "Review the recovered draft and choose a different destination");
                }
                previous = firstPublication;
                if (previous != null && !previous.path().equals(destination)) {
                    return result(
                            SaveStatus.UNCERTAIN,
                            "Reconcile the previous destination before choosing another");
                }
                if (sources.entrySet().stream()
                        .anyMatch(entry ->
                                entry.getValue() != this
                                        && ProjectDocuments.destinationAliasKey(entry.getKey())
                                                .equals(destinationKey))) {
                    return result(
                            SaveStatus.CONFLICT,
                            "The destination already has an editor or a pending save");
                }
                sources.put(sourceId, this);
                firstDestinations.put(destinationKey, this);
                firstDestinationKey = destinationKey;
                saving = true;
                draft = text;
            }
            try {
                checkCancelled(cancelled);
                if (previous == null) {
                    final var published = files.create(destination, draft, cancelled);
                    rememberFirst(
                            destination,
                            sourceId,
                            new Publication(
                                    published.fileKey(),
                                    published.snapshot().format().sha256(),
                                    published.directoryKeys()),
                            draft,
                            expectedRevision);
                }
                return bindFirst(previous != null, cancelled);
            } catch (WriteFailure failure) {
                if (previous == null && failure.publication() != null) {
                    rememberFirst(
                            destination, sourceId, failure.publication(), draft, expectedRevision);
                }
                return firstPublication == null
                        ? result(failure.status(), failure.getMessage())
                        : firstUncertain();
            } catch (ReadFailure failure) {
                if (firstPublication != null) return firstUncertain();
                return switch (failure.issue()) {
                    case INVALID_UTF8, TOO_LARGE, UNSUPPORTED_TEXT ->
                            result(
                                    SaveStatus.UNSUPPORTED,
                                    "The draft cannot be saved as supported UTF-8 text");
                    case CHANGED, NOT_ADMITTED, UNAVAILABLE ->
                            result(
                                    SaveStatus.CONFLICT,
                                    "The destination is outside editable project sources");
                    default -> result(SaveStatus.FAILED, "The draft could not be saved");
                };
            } catch (CharacterCodingException failure) {
                return result(SaveStatus.UNSUPPORTED, "The draft contains malformed Unicode");
            } catch (NoSuchFileException failure) {
                return firstPublication == null
                        ? result(SaveStatus.CONFLICT, "The destination parent does not exist")
                        : firstUncertain();
            } catch (CancellationException failure) {
                return firstPublication == null
                        ? result(SaveStatus.CANCELLED, "Save As cancelled")
                        : firstUncertain();
            } catch (IOException
                    | DirectoryIteratorException
                    | SecurityException
                    | UnsupportedOperationException failure) {
                return firstPublication == null
                        ? result(SaveStatus.FAILED, "The draft could not be saved")
                        : firstUncertain();
            } finally {
                synchronized (DefaultProjectDocuments.this) {
                    saving = false;
                    if (firstPublication == null && baseline == null) {
                        sources.remove(sourceId, this);
                        firstDestinations.remove(destinationKey, this);
                        firstDestinationKey = null;
                    }
                }
            }
        }

        private void rememberFirst(
                String destination,
                String sourceId,
                Publication publication,
                String draft,
                int persistedRevision) {
            synchronized (DefaultProjectDocuments.this) {
                firstPublication =
                        new PendingFirst(
                                destination, sourceId, publication, draft, persistedRevision);
            }
        }

        private SaveResult bindFirst(boolean reconcile, BooleanSupplier cancelled)
                throws IOException {
            final var pending = firstPublication;
            final var selected = new ProjectSourceReader.FileEntry(pending.path());
            if (!(reader.read(selected, cancelled) instanceof Snapshot observed)
                    || !editable(observed)
                    || !pending.sourceId().equals(observed.id())) {
                return firstUncertain();
            }
            if (reconcile)
                files.reconcileCreated(
                        pending.path(), observed.languageId(), pending.publication(), cancelled);
            final var verified =
                    files.observeForEdit(pending.path(), observed.languageId(), cancelled);
            if (!pending.publication().matches(verified) || !observed.equals(verified.snapshot()))
                return firstUncertain();
            synchronized (DefaultProjectDocuments.this) {
                if (!live() || sources.get(pending.sourceId()) != this) return firstUncertain();
                request = selected;
                path = observed.path();
                language = observed.languageId();
                baseline = verified;
                format = observed.format();
                savedText = pending.text();
                detachedOrigin = null;
                detachedPublication = null;
                recoveryConflict = null;
                binding = UUID.randomUUID();
                firstPublication = null;
                return new SaveResult(
                        SaveStatus.SAVED,
                        "",
                        Optional.of(
                                new Receipt(
                                        id,
                                        path,
                                        binding,
                                        pending.revision(),
                                        observed.format().sha256())),
                        Optional.of(observed));
            }
        }

        private SaveResult firstUncertain() {
            return result(
                    SaveStatus.UNCERTAIN,
                    "The new destination could not be verified and must be reconciled");
        }

        private SaveResult persist(int expectedRevision, BooleanSupplier cancelled) {
            final String draft;
            synchronized (DefaultProjectDocuments.this) {
                if (!live() || discarding || revision != expectedRevision) {
                    return result(SaveStatus.STALE, "Editor revision is no longer available");
                }
                if (saving) return result(SaveStatus.BUSY, "Another save is still running");
                if (fileReserved()) return result(SaveStatus.BUSY, "The file is busy");
                if (baseline == null)
                    return result(SaveStatus.DESTINATION_REQUIRED, "Choose a destination first");
                if (relocationIntent != null)
                    return result(SaveStatus.UNCERTAIN, "Reconcile the pending source operation");
                if (!dirty()) return result(SaveStatus.UNCHANGED, "");
                saving = true;
                draft = text;
            }
            try {
                checkCancelled(cancelled);
                reconcilePublication(cancelled);
                if (draft.equals(savedText)) return saved(SaveStatus.UNCHANGED, expectedRevision);
                final var selected = reader.read(request, cancelled);
                if (!(selected instanceof Snapshot snapshot)
                        || !editable(snapshot)
                        || !baseline.snapshot().id().equals(snapshot.id())
                        || !baseline.snapshot()
                                .format()
                                .sha256()
                                .equals(snapshot.format().sha256())) {
                    return result(
                            SaveStatus.CONFLICT,
                            "The file changed on disk or is no longer editable");
                }
                final var published = files.write(baseline, draft, format, cancelled);
                synchronized (DefaultProjectDocuments.this) {
                    baseline = published;
                    savedText = draft;
                }
                return saved(SaveStatus.SAVED, expectedRevision);
            } catch (WriteFailure failure) {
                if (failure.publication() != null) {
                    synchronized (DefaultProjectDocuments.this) {
                        uncertain =
                                new PendingPublication(
                                        failure.publication(), draft, expectedRevision);
                    }
                }
                return result(failure.status(), failure.getMessage());
            } catch (ReadFailure failure) {
                return switch (failure.issue()) {
                    case TOO_LARGE, UNSUPPORTED_TEXT, INVALID_UTF8 ->
                            result(
                                    SaveStatus.UNSUPPORTED,
                                    "The draft cannot be saved as supported UTF-8 text");
                    case CHANGED, NOT_ADMITTED, UNAVAILABLE ->
                            result(
                                    SaveStatus.CONFLICT,
                                    "The file changed on disk or is no longer editable");
                    default -> result(SaveStatus.FAILED, "The file could not be saved");
                };
            } catch (CharacterCodingException failure) {
                return result(SaveStatus.UNSUPPORTED, "The draft contains malformed Unicode");
            } catch (NoSuchFileException failure) {
                return result(SaveStatus.CONFLICT, "The file changed on disk or no longer exists");
            } catch (CancellationException failure) {
                return result(SaveStatus.CANCELLED, "Save cancelled");
            } catch (IOException
                    | DirectoryIteratorException
                    | SecurityException
                    | UnsupportedOperationException failure) {
                return result(SaveStatus.FAILED, "The file could not be saved");
            } finally {
                synchronized (DefaultProjectDocuments.this) {
                    saving = false;
                }
            }
        }

        private SaveResult saved(SaveStatus status, int requestedRevision) {
            return new SaveResult(
                    status,
                    "",
                    Optional.of(
                            new Receipt(
                                    id,
                                    path,
                                    binding,
                                    requestedRevision,
                                    baseline.snapshot().format().sha256())));
        }

        private void reconcilePublication(BooleanSupplier cancelled) throws IOException {
            if (uncertain == null) return;
            final var observed = files.observeForEdit(path, language, cancelled);
            if (!editable(observed.snapshot())
                    || !observed.snapshot().equals(reader.read(request, cancelled))) {
                throw ProjectSourceFileReader.unreconciledPublication();
            }
            final var verified = verifyPendingPublication(baseline, uncertain, observed, cancelled);
            synchronized (DefaultProjectDocuments.this) {
                reconcileObservedPublication(verified);
                if (uncertain != null) throw ProjectSourceFileReader.unreconciledPublication();
            }
        }

        private LocalSource verifyPendingPublication(
                LocalSource original,
                PendingPublication pending,
                LocalSource observed,
                BooleanSupplier cancelled)
                throws IOException {
            return pending != null && pending.publication().matches(observed)
                    ? files.reconcileWritten(original, pending.publication(), cancelled)
                    : observed;
        }

        private void reconcileObservedPublication(LocalSource observed) {
            if (uncertain == null) return;
            if (ProjectSourceFileReader.sameBaseline(observed, baseline)) {
                uncertain = null;
            } else if (uncertain.publication().matches(observed)
                    && observed.directoryKeys().equals(baseline.directoryKeys())
                    && observed.snapshot().origin() == Origin.PROJECT) {
                baseline = observed;
                savedText = uncertain.text();
                uncertain = null;
            }
        }

        @Override
        public boolean close(int expectedRevision, boolean discard) {
            try (var lease = automation.enterManual()) {
                synchronized (DefaultProjectDocuments.this) {
                    if (!canClose(expectedRevision)) return false;
                    if (!dirty()) return remove();
                    if (!discard) return false;
                }
                if (recovery.hasStarted()) return recovery.discardEditor(id, expectedRevision);
                synchronized (DefaultProjectDocuments.this) {
                    return canClose(expectedRevision) && remove();
                }
            } catch (ControlDeniedException denied) {
                return false;
            }
        }

        private void markRelocationPublished() {
            if (relocationIntent == null) return;
            final var pending = relocationIntent;
            relocationIntent =
                    new DocumentCheckpoint.Pending(
                            pending.path(),
                            pending.sourceId(),
                            pending.identity(),
                            pending.text(),
                            pending.revision(),
                            pending.kind(),
                            true);
        }

        private void rebindMoved(Request destination, LocalSource moved) {
            sources.remove(baseline.snapshot().id(), this);
            if (firstDestinationKey != null) firstDestinations.remove(firstDestinationKey, this);
            firstDestinationKey = null;
            final var observed = moved.snapshot();
            sources.put(observed.id(), this);
            request = destination;
            path = observed.path();
            language = observed.languageId();
            binding = UUID.randomUUID();
            baseline = moved;
            format = observed.format();
            relocationIntent = null;
        }

        private boolean remove() {
            if (baseline != null) sources.remove(baseline.snapshot().id(), this);
            if (firstPublication != null) sources.remove(firstPublication.sourceId(), this);
            if (pendingCopy != null) {
                sources.remove(pendingCopy.target().sourceId(), this);
                firstDestinations.remove(pendingCopy.target().key(), this);
            }
            if (firstDestinationKey != null) firstDestinations.remove(firstDestinationKey, this);
            return buffers.remove(id, this);
        }

        private boolean canClose(int expectedRevision) {
            return live()
                    && revision == expectedRevision
                    && !saving
                    && !discarding
                    && !fileReserved();
        }

        private void refresh() {
            final LocalSource original;
            final PendingPublication pending;
            synchronized (DefaultProjectDocuments.this) {
                if (!live()) return;
                if (baseline == null) {
                    revision = nextRevision();
                    return;
                }
                original = baseline;
                pending = uncertain;
            }
            LocalSource replacement = null;
            Snapshot disk = null;
            final BooleanSupplier cancelled =
                    () -> admissionsClosed || automation.snapshot().closed();
            try {
                if (reader.read(request, cancelled) instanceof Snapshot observed
                        && observed.origin() == Origin.PROJECT
                        && original.snapshot().id().equals(observed.id())
                        && path.equals(observed.path())) {
                    disk = observed;
                    if (editable(observed) && language.equals(observed.languageId())) {
                        final var local = files.observeForEdit(path, language, cancelled);
                        if (observed.equals(local.snapshot())) replacement = local;
                    }
                }
            } catch (IOException
                    | DirectoryIteratorException
                    | SecurityException
                    | UnsupportedOperationException unavailable) {
                // A failed observation cannot establish an editable baseline.
            }
            if (replacement != null) {
                try {
                    replacement =
                            verifyPendingPublication(original, pending, replacement, cancelled);
                } catch (IOException unverified) {
                    throw new java.io.UncheckedIOException(unverified);
                }
            }
            synchronized (DefaultProjectDocuments.this) {
                if (!live() || baseline != original || admissionsClosed) return;
                if (replacement != null) {
                    reconcileObservedPublication(replacement);
                    if (ProjectSourceFileReader.sameBaseline(baseline, replacement)) {
                        revision = nextRevision();
                        return;
                    }
                    if (!dirty()
                            && Objects.equals(original.fileKey(), replacement.fileKey())
                            && original.directoryKeys().equals(replacement.directoryKeys())) {
                        revision = nextRevision();
                        baseline = replacement;
                        format = replacement.snapshot().format();
                        savedText = text = normalize(replacement.snapshot().text());
                        return;
                    }
                }
                detachAfterHandoff(disk);
            }
        }

        private void detachAfterHandoff(Snapshot disk) {
            final var checkpoint = checkpoint();
            detachedOrigin = checkpoint.origin();
            detachedPublication = checkpoint.publication();
            recoveryConflict =
                    new Conflict(
                            path,
                            savedText,
                            Optional.ofNullable(disk).map(snapshot -> normalize(snapshot.text())));
            sources.remove(baseline.snapshot().id(), this);
            if (firstDestinationKey != null) firstDestinations.remove(firstDestinationKey, this);
            firstDestinationKey = null;
            baseline = null;
            uncertain = null;
            request = null;
            path = null;
            format = null;
            savedText = null;
            binding = UUID.randomUUID();
            revision = nextRevision();
        }
    }
}
