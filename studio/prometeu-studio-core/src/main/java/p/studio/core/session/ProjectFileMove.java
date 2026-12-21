package p.studio.core.session;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import p.studio.api.project.ProjectLocalStudioState;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.ProjectDocumentRecovery.Layout;
import p.studio.api.session.ProjectDocumentRecovery.Tab;
import p.studio.api.session.ProjectDocuments;
import p.studio.core.project.ProjectSourceFileReader;
import p.studio.document.api.CheckpointPublication;
import p.studio.document.api.DocumentKey;
import p.studio.document.impl.DefaultDocumentSession;
import p.studio.document.impl.TransactionalRecoveryStore;

/** Guarded moves of files that have no admitted documents. */
final class ProjectFileMove {
    private final DefaultDocumentSession documents;
    private final TransactionalRecoveryStore recovery;
    private final ProjectSourceFileReader files;
    private final Map<String, ProjectPendingMove> pending = new HashMap<>();
    private final Map<String, ProjectPendingNoMove> pendingNoMove = new HashMap<>();

    ProjectFileMove(
            DefaultDocumentSession documents,
            TransactionalRecoveryStore recovery,
            ProjectSourceFileReader files) {
        this.documents = documents;
        this.recovery = recovery;
        this.files = files;
    }

    synchronized ProjectDocuments.MovePreparation prepare(
            ProjectSourceReader.Request request, String destination, BooleanSupplier cancelled) {
        if (!(request instanceof ProjectSourceReader.FileEntry file))
            return new ProjectDocuments.MoveProblem("Select a project file");
        try {
            if (ProjectDocuments.destinationAliasKey(file.relativePath())
                    .equals(ProjectDocuments.destinationAliasKey(destination)))
                return new ProjectDocuments.MoveProblem("Choose a distinct destination");
            var original = files.observeForDelete(file.relativePath(), "text", cancelled);
            var target = files.prepareDestination(destination, cancelled);
            if (open(file.relativePath()) || open(destination))
                return new ProjectDocuments.MoveProblem("Close the open document first");
            return new ProjectFileMovePlan(this, original, target, new AtomicBoolean());
        } catch (IOException | RuntimeException failure) {
            return new ProjectDocuments.MoveProblem("Move could not be verified");
        }
    }

    synchronized ProjectDocuments.MovePreparation prepareOpen(
            ProjectSourceReader.FileEntry file,
            String destination,
            ProjectDocumentBinding binding,
            BooleanSupplier cancelled) {
        try {
            if (ProjectDocuments.destinationAliasKey(file.relativePath())
                    .equals(ProjectDocuments.destinationAliasKey(destination)))
                return new ProjectDocuments.MoveProblem("Choose a distinct destination");
            var document = binding.snapshot();
            var original =
                    files.observeForDelete(file.relativePath(), document.languageId(), cancelled);
            var target = files.prepareDestination(destination, cancelled);
            if (!document.available()
                    || !original.source().snapshot().id().equals(document.sourceId())
                    || open(destination))
                return new ProjectDocuments.MoveProblem("The open document or destination changed");
            return new ProjectOpenMovePlan(
                    this,
                    original,
                    target,
                    binding,
                    document.revision(),
                    document.dirty(),
                    new AtomicBoolean());
        } catch (IOException | RuntimeException failure) {
            return new ProjectDocuments.MoveProblem("Move could not be verified");
        }
    }

    synchronized ProjectDocuments.FileResult move(
            ProjectDocuments.MovePreview preview, BooleanSupplier cancelled) {
        if (preview instanceof ProjectOpenMovePlan plan
                && plan.owner() == this
                && plan.claimed().compareAndSet(false, true))
            return moveOpen(plan, cancelled, true);
        if (!(preview instanceof ProjectFileMovePlan plan)
                || plan.owner() != this
                || !plan.claimed().compareAndSet(false, true))
            return result(
                    ProjectDocuments.SaveStatus.STALE,
                    "",
                    "",
                    ProjectDocuments.FileEffect.NONE,
                    null,
                    null);
        return perform(plan.original(), plan.destination(), cancelled, true);
    }

    private ProjectDocuments.FileResult moveOpen(
            ProjectOpenMovePlan plan, BooleanSupplier cancelled, boolean offerUndo) {
        var before = plan.original().source().snapshot();
        var target = plan.destination();
        var binding = plan.binding();
        var document = binding.textDocument();
        var sourceKey = new DocumentKey("project", Path.of(before.path()));
        var destinationKey = new DocumentKey("project", Path.of(target.path()));
        var result = new ProjectDocuments.FileResult[1];
        try {
            documents.checkpoint(
                    Map.of(document, (long) plan.revision()),
                    () -> {
                        var state = document.snapshot();
                        if (cancelled.getAsBoolean()
                                || state.dirty() != plan.dirty()
                                || state.conflict()
                                || state.uncertain()
                                || state.unavailable()
                                || state.closed()
                                || open(target.path())) {
                            result[0] =
                                    result(
                                            ProjectDocuments.SaveStatus.CONFLICT,
                                            before.path(),
                                            before.id(),
                                            ProjectDocuments.FileEffect.NONE,
                                            null,
                                            null);
                            return;
                        }
                        var current =
                                files.observeForDelete(
                                        before.path(), before.languageId(), cancelled);
                        if (!ProjectSourceFileReader.sameBaseline(
                                        plan.original().source(), current.source())
                                || !ProjectSourceFileReader.sameMoveMetadata(
                                        plan.original(), current)
                                || !target.equals(
                                        files.prepareDestination(target.path(), cancelled))) {
                            result[0] =
                                    result(
                                            ProjectDocuments.SaveStatus.CONFLICT,
                                            before.path(),
                                            before.id(),
                                            ProjectDocuments.FileEffect.NONE,
                                            null,
                                            null);
                            return;
                        }
                        var snapshot = recovery.snapshot();
                        var layout = RecoveryLayoutCodec.decodeLayout(snapshot.layout());
                        var tabs = new ArrayList<Tab>();
                        boolean found = false;
                        for (var tab : layout.tabs()) {
                            if (!tab.id().equals(binding.snapshot().id())) {
                                tabs.add(tab);
                                continue;
                            }
                            if (found || tab.revision() != plan.revision())
                                throw new IOException("Open tab changed");
                            found = true;
                            tabs.add(
                                    new Tab(
                                            tab.id(),
                                            new CodeDocumentRef(
                                                    ProjectLocalStudioState.CodeDocumentRef.Kind
                                                            .FILE,
                                                    target.path()),
                                            tab.revision(),
                                            tab.pinned(),
                                            tab.caret(),
                                            tab.anchor(),
                                            tab.scrollX(),
                                            tab.scrollY()));
                        }
                        if (!found) throw new IOException("Open tab is not durable");
                        var next =
                                RecoveryLayoutCodec.encodeLayout(
                                        new Layout(tabs, layout.activeId()));
                        var token = documents.recoveryToken(sourceKey);
                        var moved = new ProjectSourceFileReader.LocalSource[1];
                        var attempted = new boolean[1];
                        var encoder = Base64.getEncoder();
                        var intent =
                                "move\n"
                                        + encoder.encodeToString(
                                                before.path().getBytes(StandardCharsets.UTF_8))
                                        + "\n"
                                        + encoder.encodeToString(
                                                target.path().getBytes(StandardCharsets.UTF_8));
                        documents.beginRelocation(document);
                        var intentId = UUID.randomUUID();
                        var intentBytes = intent.getBytes(StandardCharsets.UTF_8);
                        try {
                            var committed = new boolean[1];
                            documents.withRecoveryLock(() ->
                                    committed[0] =
                                            recovery.publishFileMoveForAdoption(
                                                    intentId,
                                                    intentBytes,
                                                    () -> {
                                                        attempted[0] = true;
                                                        moved[0] =
                                                                files.move(
                                                                        plan.original(),
                                                                        target,
                                                                        ignored -> {},
                                                                        cancelled);
                                                        pending.put(
                                                                before.path(),
                                                                new ProjectPendingMove(
                                                                        before,
                                                                        moved[0],
                                                                        plan.original(),
                                                                        binding,
                                                                        sourceKey,
                                                                        destinationKey,
                                                                        intentId,
                                                                        intentBytes,
                                                                        next,
                                                                        offerUndo));
                                                        return true;
                                                    },
                                                    snapshot.revision(),
                                                    snapshot.layout(),
                                                    next,
                                                    sourceKey,
                                                    token,
                                                    destinationKey,
                                                    () ->
                                                            adoptCandidate(
                                                                    pending.get(before.path()))));
                            if (!committed[0]) {
                                if (!attempted[0]) documents.cancelRelocation(document);
                                result[0] =
                                        result(
                                                attempted[0]
                                                        ? ProjectDocuments.SaveStatus.UNCERTAIN
                                                        : ProjectDocuments.SaveStatus.STALE,
                                                moved[0] == null ? before.path() : target.path(),
                                                moved[0] == null ? before.id() : target.id(),
                                                moved[0] == null
                                                        ? ProjectDocuments.FileEffect.NONE
                                                        : ProjectDocuments.FileEffect.MOVED,
                                                null,
                                                null);
                                return;
                            }
                            result[0] = completedMove(pending.remove(before.path()));
                        } catch (IOException | RuntimeException failure) {
                            if (!attempted[0]) documents.cancelRelocation(document);
                            boolean effect =
                                    moved[0] != null
                                            || failure
                                                            instanceof
                                                            ProjectSourceFileReader.WriteFailure
                                                                    write
                                                    && write.publication() != null;
                            result[0] =
                                    result(
                                            ProjectDocuments.SaveStatus.UNCERTAIN,
                                            effect ? target.path() : before.path(),
                                            effect ? target.id() : before.id(),
                                            effect
                                                    ? ProjectDocuments.FileEffect.MOVED
                                                    : ProjectDocuments.FileEffect.NONE,
                                            null,
                                            null);
                        }
                    });
            return result[0] == null
                    ? result(
                            ProjectDocuments.SaveStatus.STALE,
                            before.path(),
                            before.id(),
                            ProjectDocuments.FileEffect.NONE,
                            null,
                            null)
                    : result[0];
        } catch (IOException | RuntimeException failure) {
            return result(
                    ProjectDocuments.SaveStatus.FAILED,
                    before.path(),
                    before.id(),
                    ProjectDocuments.FileEffect.NONE,
                    null,
                    null);
        }
    }

    /** Resolves a reviewed move using only observed state; never repeats the move. */
    synchronized ProjectDocuments.FileResult resolveReviewed(
            ProjectFileIntentReview review,
            ProjectDocumentBinding binding,
            BooleanSupplier cancelled) {
        if (!review.operation().equals("move")
                || review.destination() == null
                || cancelled.getAsBoolean())
            return result(
                    ProjectDocuments.SaveStatus.STALE,
                    review.path(),
                    "",
                    ProjectDocuments.FileEffect.NONE,
                    null,
                    null);
        var source = new DocumentKey("project", Path.of(review.path()));
        var destination = new DocumentKey("project", Path.of(review.destination()));
        try {
            var snapshot = recovery.snapshot();
            var committed =
                    recovery.fileMoveAdoptionCommitted(
                            review.id(), review.intent(), snapshot.layout(), source, destination);
            if (committed && binding == null) {
                var accepted = new boolean[1];
                documents.checkpoint(
                        Map.of(),
                        () ->
                                documents.withRecoveryLock(() ->
                                        accepted[0] =
                                                recovery.acknowledgeReviewedCommittedMove(
                                                        review.id(),
                                                        review.intent(),
                                                        snapshot.layout(),
                                                        source,
                                                        destination,
                                                        () ->
                                                                reviewStillCurrent(
                                                                        review, cancelled))));
                return result(
                        accepted[0]
                                ? ProjectDocuments.SaveStatus.SAVED
                                : ProjectDocuments.SaveStatus.STALE,
                        review.destination(),
                        "",
                        ProjectDocuments.FileEffect.NONE,
                        null,
                        null);
            }
            if (committed
                    && binding != null
                    && review.vacant() != null
                    && review.destinationObserved() != null) {
                var document = binding.textDocument();
                if (!documents.relocationPending(document)) {
                    if (document.snapshot().uncertain())
                        return result(
                                ProjectDocuments.SaveStatus.CONFLICT,
                                review.path(),
                                "",
                                ProjectDocuments.FileEffect.NONE,
                                null,
                                null);
                    documents.beginRelocation(document);
                }
                var candidate =
                        new ProjectPendingMove(
                                binding.sourceSnapshot(),
                                review.destinationObserved(),
                                null,
                                binding,
                                source,
                                destination,
                                review.id(),
                                review.intent(),
                                snapshot.layout(),
                                false);
                pending.put(review.path(), candidate);
                var accepted = new boolean[1];
                documents.checkpointRelocation(
                        document,
                        document.snapshot().revision(),
                        () ->
                                documents.withRecoveryLock(() ->
                                        accepted[0] =
                                                recovery.retryFileMoveAdoption(
                                                        review.id(),
                                                        review.intent(),
                                                        snapshot.layout(),
                                                        source,
                                                        destination,
                                                        () ->
                                                                reviewStillCurrent(
                                                                                review, cancelled)
                                                                        && adoptCandidate(
                                                                                candidate))));
                if (!accepted[0])
                    return result(
                            ProjectDocuments.SaveStatus.UNCERTAIN,
                            review.path(),
                            "",
                            ProjectDocuments.FileEffect.NONE,
                            null,
                            null);
                pending.remove(review.path());
                return completedMove(candidate);
            }
            if (review.observed() != null && review.destinationVacant() != null) {
                pendingNoMove.put(
                        review.path(),
                        new ProjectPendingNoMove(
                                review, snapshot.revision(), snapshot.layout(), binding));
                return retryNoMove(review.path(), cancelled);
            }
            if (binding == null && review.vacant() != null && review.destinationObserved() != null)
                return resolveReviewedClosed(review, cancelled);
            if (binding == null || review.vacant() == null || review.destinationObserved() == null)
                return result(
                        ProjectDocuments.SaveStatus.CONFLICT,
                        review.path(),
                        "",
                        ProjectDocuments.FileEffect.NONE,
                        null,
                        null);
            var document = binding.textDocument();
            if (!documents.relocationPending(document)) {
                if (document.snapshot().uncertain())
                    return result(
                            ProjectDocuments.SaveStatus.CONFLICT,
                            review.path(),
                            "",
                            ProjectDocuments.FileEffect.NONE,
                            null,
                            null);
                documents.beginRelocation(document);
            }
            var layout = RecoveryLayoutCodec.decodeLayout(snapshot.layout());
            var tabs = new ArrayList<Tab>();
            boolean found = false;
            for (var tab : layout.tabs()) {
                if (!tab.id().equals(binding.snapshot().id())) {
                    tabs.add(tab);
                    continue;
                }
                found = true;
                tabs.add(
                        new Tab(
                                tab.id(),
                                new CodeDocumentRef(
                                        ProjectLocalStudioState.CodeDocumentRef.Kind.FILE,
                                        review.destination()),
                                tab.revision(),
                                tab.pinned(),
                                tab.caret(),
                                tab.anchor(),
                                tab.scrollX(),
                                tab.scrollY()));
            }
            if (!found) throw new IOException("Open tab is not durable");
            var next = RecoveryLayoutCodec.encodeLayout(new Layout(tabs, layout.activeId()));
            var candidate =
                    new ProjectPendingMove(
                            binding.sourceSnapshot(),
                            review.destinationObserved(),
                            null,
                            binding,
                            source,
                            destination,
                            review.id(),
                            review.intent(),
                            next,
                            false);
            var accepted = new boolean[1];
            documents.checkpointRelocation(
                    document,
                    document.snapshot().revision(),
                    () ->
                            documents.withRecoveryLock(() -> {
                                var token = documents.recoveryToken(source);
                                accepted[0] =
                                        recovery.adoptReviewedFileMove(
                                                review.id(),
                                                review.intent(),
                                                snapshot.revision(),
                                                snapshot.layout(),
                                                next,
                                                source,
                                                token,
                                                destination,
                                                () -> reviewStillCurrent(review, cancelled),
                                                () -> {
                                                    pending.put(review.path(), candidate);
                                                    return adoptCandidate(candidate);
                                                });
                            }));
            if (!accepted[0])
                return result(
                        ProjectDocuments.SaveStatus.UNCERTAIN,
                        review.path(),
                        "",
                        ProjectDocuments.FileEffect.NONE,
                        null,
                        null);
            pending.remove(review.path());
            return completedMove(candidate);
        } catch (IOException | RuntimeException failure) {
            return result(
                    ProjectDocuments.SaveStatus.UNCERTAIN,
                    review.path(),
                    "",
                    ProjectDocuments.FileEffect.NONE,
                    null,
                    null);
        }
    }

    private ProjectDocuments.FileResult resolveReviewedClosed(
            ProjectFileIntentReview review, BooleanSupplier cancelled) throws IOException {
        var source = new DocumentKey("project", Path.of(review.path()));
        var destination = new DocumentKey("project", Path.of(review.destination()));
        var accepted = new boolean[1];
        documents.checkpoint(
                Map.of(),
                () ->
                        documents.withRecoveryLock(() -> {
                            if (documents.hasOpen(source) || documents.hasOpen(destination)) return;
                            var token = documents.claimRecoveryToken(source);
                            var snapshot = recovery.snapshot();
                            var layout =
                                    snapshot.layout().length == 0
                                            ? new Layout(List.of(), null)
                                            : RecoveryLayoutCodec.decodeLayout(snapshot.layout());
                            var tabs = new ArrayList<Tab>();
                            for (var tab : layout.tabs()) {
                                var ref = tab.source();
                                if (ref != null
                                        && ref.kind()
                                                == ProjectLocalStudioState.CodeDocumentRef.Kind.FILE
                                        && ProjectDocuments.destinationAliasKey(ref.value())
                                                .equals(
                                                        ProjectDocuments.destinationAliasKey(
                                                                review.path()))) {
                                    tab =
                                            new Tab(
                                                    tab.id(),
                                                    new CodeDocumentRef(
                                                            ProjectLocalStudioState.CodeDocumentRef
                                                                    .Kind.FILE,
                                                            review.destination()),
                                                    tab.revision(),
                                                    tab.pinned(),
                                                    tab.caret(),
                                                    tab.anchor(),
                                                    tab.scrollX(),
                                                    tab.scrollY());
                                }
                                tabs.add(tab);
                            }
                            var next =
                                    RecoveryLayoutCodec.encodeLayout(
                                            new Layout(tabs, layout.activeId()));
                            accepted[0] =
                                    recovery.adoptReviewedFileMove(
                                            review.id(),
                                            review.intent(),
                                            snapshot.revision(),
                                            snapshot.layout(),
                                            next,
                                            source,
                                            token,
                                            destination,
                                            () -> reviewStillCurrent(review, cancelled),
                                            () -> true);
                            if (accepted[0])
                                documents.adoptRecoveryToken(source, destination, review.id());
                        }));
        return result(
                accepted[0]
                        ? ProjectDocuments.SaveStatus.SAVED
                        : ProjectDocuments.SaveStatus.UNCERTAIN,
                review.destination(),
                review.destinationObserved().snapshot().id(),
                accepted[0] ? ProjectDocuments.FileEffect.MOVED : ProjectDocuments.FileEffect.NONE,
                null,
                null);
    }

    private boolean reviewStillCurrent(ProjectFileIntentReview review, BooleanSupplier cancelled)
            throws IOException {
        if (cancelled.getAsBoolean()) return false;
        if (review.observed() != null) {
            var current = files.observeForEdit(review.path(), "text", cancelled);
            if (!ProjectSourceFileReader.sameBaseline(current, review.observed())) return false;
        } else if (review.vacant() == null
                || !review.vacant().equals(files.prepareDestination(review.path(), cancelled)))
            return false;
        if (review.destinationObserved() != null) {
            var current = files.observeForEdit(review.destination(), "text", cancelled);
            if (!ProjectSourceFileReader.sameBaseline(current, review.destinationObserved()))
                return false;
        } else if (review.destinationVacant() == null
                || !review.destinationVacant()
                        .equals(files.prepareDestination(review.destination(), cancelled)))
            return false;
        return true;
    }

    synchronized List<ProjectDocuments.FileIntentReview> pendingReviews() {
        var reviews = new ArrayList<ProjectDocuments.FileIntentReview>();
        pending.values().stream().map(ProjectPendingMoveReview::new).forEach(reviews::add);
        pendingNoMove.values().stream().map(ProjectPendingNoMoveReview::new).forEach(reviews::add);
        return List.copyOf(reviews);
    }

    private ProjectDocuments.FileResult retryNoMove(String path, BooleanSupplier cancelled) {
        var candidate = pendingNoMove.get(path);
        if (candidate == null || cancelled.getAsBoolean())
            return result(
                    ProjectDocuments.SaveStatus.STALE,
                    path,
                    "",
                    ProjectDocuments.FileEffect.NONE,
                    null,
                    null);
        var review = candidate.review();
        try {
            var accepted = new boolean[1];
            CheckpointPublication action =
                    () ->
                            documents.withRecoveryLock(() ->
                                    accepted[0] =
                                            recovery.acknowledgeReviewedNoMove(
                                                    review.id(),
                                                    review.intent(),
                                                    candidate.revision(),
                                                    candidate.layout(),
                                                    () -> reviewStillCurrent(review, cancelled)));
            if (candidate.binding() == null) {
                documents.checkpoint(Map.of(), action);
            } else {
                var document = candidate.binding().textDocument();
                if (!documents.relocationPending(document)) {
                    if (document.snapshot().uncertain())
                        return result(
                                ProjectDocuments.SaveStatus.CONFLICT,
                                path,
                                "",
                                ProjectDocuments.FileEffect.NONE,
                                null,
                                null);
                    documents.beginRelocation(document);
                }
                documents.checkpointRelocation(document, document.snapshot().revision(), action);
                if (accepted[0]) documents.cancelRelocation(document);
            }
            if (!accepted[0])
                return result(
                        ProjectDocuments.SaveStatus.UNCERTAIN,
                        path,
                        "",
                        ProjectDocuments.FileEffect.NONE,
                        null,
                        null);
            pendingNoMove.remove(path);
            return result(
                    ProjectDocuments.SaveStatus.SAVED,
                    path,
                    "",
                    ProjectDocuments.FileEffect.NONE,
                    null,
                    null);
        } catch (IOException | RuntimeException failure) {
            return result(
                    ProjectDocuments.SaveStatus.UNCERTAIN,
                    path,
                    "",
                    ProjectDocuments.FileEffect.NONE,
                    null,
                    null);
        }
    }

    private boolean adoptCandidate(ProjectPendingMove candidate) throws IOException {
        if (candidate == null) return false;
        var moved = candidate.moved();
        var document = candidate.binding().textDocument();
        if (document.snapshot().key().equals(candidate.source())) {
            if (!documents.adoptRelocation(
                    document,
                    candidate.destination(),
                    candidate.token(),
                    String.valueOf(moved.fileKey()))) return false;
            candidate.binding().bindSource(moved.snapshot());
        } else if (!document.snapshot().key().equals(candidate.destination())) return false;
        var current =
                files.observeForEdit(
                        candidate.destination().path().toString(),
                        moved.snapshot().languageId(),
                        () -> false);
        return ProjectSourceFileReader.sameBaseline(current, moved);
    }

    private ProjectDocuments.FileResult completedMove(ProjectPendingMove candidate) {
        documents.cancelRelocation(candidate.binding().textDocument());
        var moved = candidate.moved();
        var relocation =
                new ProjectDocuments.FileRelocation(
                        candidate.before().id(),
                        candidate.before().path(),
                        Optional.of(candidate.binding().snapshot()),
                        Optional.of(moved.snapshot()));
        var undo =
                candidate.offerUndo()
                        ? new ProjectOpenMoveUndo(
                                this,
                                candidate.binding(),
                                candidate.binding().snapshot().revision(),
                                moved,
                                candidate.original())
                        : null;
        return new ProjectDocuments.FileResult(
                ProjectDocuments.SaveStatus.SAVED,
                "",
                ProjectDocuments.FileEffect.MOVED,
                moved.snapshot().path(),
                moved.snapshot().id(),
                Optional.ofNullable(undo),
                Optional.of(relocation));
    }

    synchronized ProjectDocuments.FileResult retryAdoption(String path, BooleanSupplier cancelled) {
        if (pendingNoMove.containsKey(path)) return retryNoMove(path, cancelled);
        var candidate = pending.get(path);
        if (candidate == null)
            return result(
                    ProjectDocuments.SaveStatus.STALE,
                    path,
                    "",
                    ProjectDocuments.FileEffect.NONE,
                    null,
                    null);
        if (cancelled.getAsBoolean())
            return result(
                    ProjectDocuments.SaveStatus.CANCELLED,
                    path,
                    candidate.before().id(),
                    ProjectDocuments.FileEffect.NONE,
                    null,
                    null);
        try {
            var accepted = new boolean[1];
            documents.withRecoveryLock(() -> {
                accepted[0] =
                        recovery.retryFileMoveAdoption(
                                candidate.token(),
                                candidate.intent(),
                                candidate.layout(),
                                candidate.source(),
                                candidate.destination(),
                                () -> adoptCandidate(candidate));
                if (!accepted[0]
                        && candidate
                                .binding()
                                .textDocument()
                                .snapshot()
                                .key()
                                .equals(candidate.destination())
                        && adoptCandidate(candidate))
                    accepted[0] =
                            recovery.acknowledgeFileMove(
                                    candidate.token(),
                                    candidate.intent(),
                                    candidate.layout(),
                                    candidate.source(),
                                    candidate.destination());
            });
            if (!accepted[0])
                return result(
                        ProjectDocuments.SaveStatus.UNCERTAIN,
                        path,
                        candidate.before().id(),
                        ProjectDocuments.FileEffect.MOVED,
                        null,
                        null);
            pending.remove(path);
            return completedMove(candidate);
        } catch (IOException | RuntimeException failure) {
            return result(
                    ProjectDocuments.SaveStatus.UNCERTAIN,
                    path,
                    candidate.before().id(),
                    ProjectDocuments.FileEffect.MOVED,
                    null,
                    null);
        }
    }

    synchronized ProjectDocuments.FileResult undo(
            ProjectDocuments.FileUndo token, BooleanSupplier cancelled) {
        if (token instanceof ProjectOpenMoveUndo openUndo) return undoOpen(openUndo, cancelled);
        if (!(token instanceof ProjectFileMoveUndo undo) || undo.owner != this || undo.used)
            return result(
                    ProjectDocuments.SaveStatus.STALE,
                    "",
                    "",
                    ProjectDocuments.FileEffect.NONE,
                    null,
                    null);
        try {
            var current = files.observeForDelete(undo.moved.snapshot().path(), "text", cancelled);
            if (!ProjectSourceFileReader.sameBaseline(current.source(), undo.moved)
                    || !ProjectSourceFileReader.sameMoveMetadata(current, undo.original))
                return result(
                        ProjectDocuments.SaveStatus.CONFLICT,
                        undo.moved.snapshot().path(),
                        undo.moved.snapshot().id(),
                        ProjectDocuments.FileEffect.NONE,
                        null,
                        null);
            var target =
                    files.prepareDestination(undo.original.source().snapshot().path(), cancelled);
            if (!target.directoryKeys().equals(undo.original.source().directoryKeys()))
                return result(
                        ProjectDocuments.SaveStatus.CONFLICT,
                        target.path(),
                        target.id(),
                        ProjectDocuments.FileEffect.NONE,
                        null,
                        null);
            var result = perform(current, target, cancelled, false);
            if (result.effect() == ProjectDocuments.FileEffect.MOVED) undo.used = true;
            return result;
        } catch (IOException | RuntimeException failure) {
            return result(
                    ProjectDocuments.SaveStatus.FAILED,
                    undo.moved.snapshot().path(),
                    undo.moved.snapshot().id(),
                    ProjectDocuments.FileEffect.NONE,
                    null,
                    null);
        }
    }

    private ProjectDocuments.FileResult undoOpen(
            ProjectOpenMoveUndo undo, BooleanSupplier cancelled) {
        if (undo.owner != this || undo.used)
            return result(
                    ProjectDocuments.SaveStatus.STALE,
                    "",
                    "",
                    ProjectDocuments.FileEffect.NONE,
                    null,
                    null);
        try {
            var state = undo.binding.snapshot();
            if (!state.available()
                    || state.revision() != undo.revision
                    || !undo.moved.snapshot().id().equals(state.sourceId()))
                return result(
                        ProjectDocuments.SaveStatus.STALE,
                        undo.moved.snapshot().path(),
                        undo.moved.snapshot().id(),
                        ProjectDocuments.FileEffect.NONE,
                        null,
                        null);
            var current =
                    files.observeForDelete(
                            undo.moved.snapshot().path(), state.languageId(), cancelled);
            if (!ProjectSourceFileReader.sameBaseline(current.source(), undo.moved)
                    || !ProjectSourceFileReader.sameMoveMetadata(current, undo.original))
                return result(
                        ProjectDocuments.SaveStatus.CONFLICT,
                        state.path(),
                        state.sourceId(),
                        ProjectDocuments.FileEffect.NONE,
                        null,
                        null);
            var destination =
                    files.prepareDestination(undo.original.source().snapshot().path(), cancelled);
            if (!destination.directoryKeys().equals(undo.original.source().directoryKeys()))
                return result(
                        ProjectDocuments.SaveStatus.CONFLICT,
                        destination.path(),
                        destination.id(),
                        ProjectDocuments.FileEffect.NONE,
                        null,
                        null);
            var plan =
                    new ProjectOpenMovePlan(
                            this,
                            current,
                            destination,
                            undo.binding,
                            undo.revision,
                            state.dirty(),
                            new AtomicBoolean(true));
            var result = moveOpen(plan, cancelled, false);
            if (result.effect() == ProjectDocuments.FileEffect.MOVED) undo.used = true;
            return result;
        } catch (IOException | RuntimeException failure) {
            return result(
                    ProjectDocuments.SaveStatus.FAILED,
                    undo.moved.snapshot().path(),
                    undo.moved.snapshot().id(),
                    ProjectDocuments.FileEffect.NONE,
                    null,
                    null);
        }
    }

    private ProjectDocuments.FileResult perform(
            ProjectSourceFileReader.DeletionSource original,
            ProjectSourceFileReader.VacantDestination target,
            BooleanSupplier cancelled,
            boolean offerUndo) {
        var before = original.source().snapshot();
        try {
            var result = new ProjectDocuments.FileResult[1];
            documents.checkpoint(
                    Map.of(),
                    () -> {
                        if (cancelled.getAsBoolean()) {
                            result[0] =
                                    result(
                                            ProjectDocuments.SaveStatus.CANCELLED,
                                            before.path(),
                                            before.id(),
                                            ProjectDocuments.FileEffect.NONE,
                                            null,
                                            null);
                            return;
                        }
                        if (open(before.path()) || open(target.path())) {
                            result[0] =
                                    result(
                                            ProjectDocuments.SaveStatus.BUSY,
                                            before.path(),
                                            before.id(),
                                            ProjectDocuments.FileEffect.NONE,
                                            null,
                                            null);
                            return;
                        }
                        var current = files.observeForDelete(before.path(), "text", cancelled);
                        if (!ProjectSourceFileReader.sameBaseline(
                                        original.source(), current.source())
                                || !ProjectSourceFileReader.sameMoveMetadata(original, current)
                                || !target.equals(
                                        files.prepareDestination(target.path(), cancelled))) {
                            result[0] =
                                    result(
                                            ProjectDocuments.SaveStatus.CONFLICT,
                                            before.path(),
                                            before.id(),
                                            ProjectDocuments.FileEffect.NONE,
                                            null,
                                            null);
                            return;
                        }
                        var moved = new ProjectSourceFileReader.LocalSource[1];
                        var encoder = Base64.getEncoder();
                        var intent =
                                "move\n"
                                        + encoder.encodeToString(
                                                before.path().getBytes(StandardCharsets.UTF_8))
                                        + "\n"
                                        + encoder.encodeToString(
                                                target.path().getBytes(StandardCharsets.UTF_8));
                        try {
                            recovery.publishFileIntent(
                                    intent.getBytes(StandardCharsets.UTF_8),
                                    () -> {
                                        moved[0] =
                                                files.move(
                                                        original, target, ignored -> {}, cancelled);
                                        return true;
                                    });
                            var undo =
                                    offerUndo
                                            ? new ProjectFileMoveUndo(this, moved[0], original)
                                            : null;
                            result[0] =
                                    result(
                                            ProjectDocuments.SaveStatus.SAVED,
                                            target.path(),
                                            target.id(),
                                            ProjectDocuments.FileEffect.MOVED,
                                            undo,
                                            before);
                        } catch (IOException | RuntimeException failure) {
                            boolean effect =
                                    moved[0] != null
                                            || failure
                                                            instanceof
                                                            ProjectSourceFileReader.WriteFailure
                                                                    write
                                                    && write.publication() != null;
                            result[0] =
                                    result(
                                            ProjectDocuments.SaveStatus.UNCERTAIN,
                                            effect ? target.path() : before.path(),
                                            effect ? target.id() : before.id(),
                                            effect
                                                    ? ProjectDocuments.FileEffect.MOVED
                                                    : ProjectDocuments.FileEffect.NONE,
                                            null,
                                            effect ? before : null);
                        }
                    });
            return result[0] == null
                    ? result(
                            ProjectDocuments.SaveStatus.BUSY,
                            before.path(),
                            before.id(),
                            ProjectDocuments.FileEffect.NONE,
                            null,
                            null)
                    : result[0];
        } catch (IOException | RuntimeException failure) {
            return result(
                    ProjectDocuments.SaveStatus.FAILED,
                    before.path(),
                    before.id(),
                    ProjectDocuments.FileEffect.NONE,
                    null,
                    null);
        }
    }

    private boolean open(String path) {
        return documents.hasOpen(new DocumentKey("project", Path.of(path)));
    }

    private static ProjectDocuments.FileResult result(
            ProjectDocuments.SaveStatus status,
            String path,
            String id,
            ProjectDocuments.FileEffect effect,
            ProjectDocuments.FileUndo undo,
            ProjectSourceReader.Snapshot previous) {
        var relocation =
                previous == null
                        ? Optional.<ProjectDocuments.FileRelocation>empty()
                        : Optional.of(
                                new ProjectDocuments.FileRelocation(
                                        previous.id(),
                                        previous.path(),
                                        Optional.empty(),
                                        Optional.empty()));
        return new ProjectDocuments.FileResult(
                status, status.name(), effect, path, id, Optional.ofNullable(undo), relocation);
    }
}
