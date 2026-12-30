package p.studio.core.session;

import java.io.IOException;
import java.nio.file.Path;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import p.studio.api.automation.ManualLease;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.ProjectDocuments;
import p.studio.document.api.DocumentKey;
import p.studio.document.impl.DefaultDocumentSession;

/**
 * Adapts the document authority to the existing editor contract. Remove when the editor consumes
 * the document API directly.
 */
final class ProjectDocumentAdapter implements ProjectDocuments {
    private final java.util.Set<ProjectDocumentBinding> bindings =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Object highlightLifecycleLock = new Object();
    private volatile long highlightLifecycle;

    private void changeBindings(Runnable change) {
        synchronized (highlightLifecycleLock) {
            highlightLifecycle++;
            try {
                change.run();
            } finally {
                highlightLifecycle++;
            }
        }
    }

    private void removeBindings(java.util.Collection<ProjectDocumentBinding> removed) {
        java.util.List<ProjectDocumentBinding> actual;
        synchronized (highlightLifecycleLock) {
            actual = removed.stream().filter(bindings::contains).toList();
            if (actual.isEmpty()) return;
            changeBindings(() -> bindings.removeAll(java.util.Set.copyOf(actual)));
        }
        for (var binding : actual) {
            var unsubscribe = highlightSubscriptions.remove(binding);
            if (unsubscribe != null) unsubscribe.run();
        }
        highlightChanged();
    }

    long highlightLifecycle() {
        return highlightLifecycle;
    }

    java.util.Optional<p.studio.document.api.TextDocument> highlightDocument(
            java.util.UUID bindingId, String sourceId, String origin) {
        return bindings.stream()
                .filter(binding ->
                        binding.bindingId().equals(bindingId)
                                && binding.sourceSnapshot().id().equals(sourceId)
                                && binding.sourceSnapshot().origin().name().equals(origin))
                .map(ProjectDocumentBinding::textDocument)
                .findFirst();
    }

    java.util.Map<p.studio.document.api.TextDocument, Long> highlightDocumentStamps() {
        var stamps = new java.util.HashMap<p.studio.document.api.TextDocument, Long>();
        for (var binding : bindings) {
            var document = binding.textDocument();
            stamps.put(document, DefaultDocumentSession.stateStamp(document));
        }
        return stamps;
    }

    private final java.util.Map<p.studio.document.api.TextDocument, Integer> admissions =
            new java.util.IdentityHashMap<>();
    private final java.util.Set<Runnable> highlightListeners =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final java.util.Map<ProjectDocumentBinding, Runnable> highlightSubscriptions =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final DefaultDocumentSession documents;
    private SceneDocumentRegistry sceneRegistry;
    private volatile java.util.function.Supplier<java.util.concurrent.CompletionStage<Void>>
            sceneOperations = () -> java.util.concurrent.CompletableFuture.completedFuture(null);

    @Override
    public void setSceneOperationBarrier(
            java.util.function.Supplier<java.util.concurrent.CompletionStage<Void>> barrier) {
        sceneOperations = java.util.Objects.requireNonNull(barrier);
    }

    java.util.concurrent.CompletionStage<Void> pendingSceneOperations() {
        return sceneOperations.get();
    }

    void configureScenes(SceneDocumentRegistry scenes) {
        sceneRegistry = java.util.Objects.requireNonNull(scenes);
    }

    SceneDocumentRegistry scenes() {
        return sceneRegistry;
    }

    @Override
    public java.util.concurrent.CompletionStage<Void> saveScenes() {
        return pendingSceneOperations()
                .thenCompose(ignored ->
                        sceneRegistry == null
                                ? java.util.concurrent.CompletableFuture.completedFuture(null)
                                : sceneRegistry.publishOpenScenes());
    }

    @Override
    public java.util.concurrent.CompletionStage<Boolean> hasUnsavedScenes() {
        return pendingSceneOperations()
                .thenApply(ignored -> sceneRegistry != null && sceneRegistry.hasUnsavedScenes());
    }

    @Override
    public java.util.concurrent.CompletionStage<Void> discardSceneChanges() {
        return pendingSceneOperations()
                .thenCompose(ignored ->
                        sceneRegistry == null
                                ? java.util.concurrent.CompletableFuture.completedFuture(null)
                                : sceneRegistry.discardChanges());
    }

    @Override
    public java.util.concurrent.CompletionStage<Void> prepareSceneClose() {
        return pendingSceneOperations()
                .thenCompose(ignored ->
                        sceneRegistry == null
                                ? java.util.concurrent.CompletableFuture.completedFuture(null)
                                : sceneRegistry.prepareClose());
    }

    @Override
    public java.util.concurrent.CompletionStage<java.util.List<SceneConflict>> sceneConflicts() {
        return sceneRegistry == null
                ? java.util.concurrent.CompletableFuture.completedFuture(java.util.List.of())
                : sceneRegistry.conflicts();
    }

    @Override
    public java.util.concurrent.CompletionStage<Void> resolveSceneConflict(
            SceneConflict conflict, SceneConflictChoice choice) {
        return sceneRegistry == null
                ? ProjectDocuments.super.resolveSceneConflict(conflict, choice)
                : sceneRegistry.resolve(conflict, choice);
    }

    private volatile java.util.Set<Path> documentationIndices = java.util.Set.of();
    private final HighlightProjectSourceVersions highlightSourceVersions =
            new HighlightProjectSourceVersions();
    private final Supplier<ManualLease> manual;
    private final InstalledDocumentOrigins installed;
    private ProjectDraftPublication draftPublication;
    private ProjectRecoveryAdapter recovery;
    private ProjectFileCreation fileCreation;
    private ProjectFileDeletion fileDeletion;
    private ProjectFileMove fileMove;
    private ProjectResourceTransactions resourceTransactions;
    private java.util.function.LongSupplier controlGeneration = () -> 0;
    private Runnable closeAction = () -> {};
    private String draftLanguage = "text";
    private ProjectSourceReader sourceReader;
    private p.studio.core.project.ProjectSourceFileReader sourceFiles;
    private volatile java.util.function.Function<
                    java.util.List<String>, java.util.concurrent.CompletionStage<Boolean>>
            handoffConfirmation =
                    _ -> java.util.concurrent.CompletableFuture.completedFuture(false);

    ProjectDocumentAdapter(
            DefaultDocumentSession documents,
            Supplier<ManualLease> manual,
            InstalledDocumentOrigins installed) {
        this.documents = documents;
        this.manual = manual;
        this.installed = installed;
    }

    private p.studio.api.session.ProjectSemanticRename semanticRename;

    void configureSemanticRename(
            p.studio.api.session.ProjectHighlightContext context,
            p.studio.language.api.LanguageCatalog catalog) {
        semanticRename =
                new ProjectSemanticRenameService(
                        context,
                        this,
                        id ->
                                catalog.find(id)
                                        .flatMap(p.studio.language.api.LanguageProvider::rename));
    }

    @Override
    public java.util.Optional<p.studio.api.session.ProjectSemanticRename> semanticRename() {
        return java.util.Optional.ofNullable(semanticRename);
    }

    void configureControlGeneration(java.util.function.LongSupplier generation) {
        controlGeneration = generation;
    }

    void configureSourceReader(ProjectSourceReader reader) {
        sourceReader = reader;
    }

    void configureDraftPublication(
            p.studio.document.impl.TransactionalRecoveryStore recovery,
            p.studio.core.project.ProjectSourceFileReader files,
            String language) {
        this.draftLanguage = language;
        this.sourceFiles = files;
        this.draftPublication = new ProjectDraftPublication(documents, recovery, files, language);
        this.recovery = new ProjectRecoveryAdapter(this, documents, recovery, files, language);
        this.fileCreation = new ProjectFileCreation(documents, recovery, files);
        this.fileDeletion = new ProjectFileDeletion(documents, recovery, files);
        this.fileMove = new ProjectFileMove(documents, recovery, files);
        this.resourceTransactions =
                new ProjectResourceTransactions(
                        this,
                        documents,
                        recovery,
                        files,
                        () -> sourceReader,
                        () -> controlGeneration.getAsLong());
    }

    @Override
    public synchronized Preparation prepare(
            ProjectSourceReader.Request request,
            ProjectSourceReader.Snapshot observed,
            BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) return new Problem("Opening cancelled");
        Path registered = null;
        boolean submitted = false;
        try (var _ = manual.get()) {
            DocumentKey key;
            if (request instanceof ProjectSourceReader.InstalledSource source
                    && installed != null) {
                registered = installed.registerInstalledDocument(source.sourceId());
                key = new DocumentKey("installed", registered);
            } else if (observed.origin() == ProjectSourceReader.Origin.PROJECT) {
                key = new DocumentKey("project", Path.of(observed.path()));
            } else {
                return new Problem("Installed source document binding is unavailable");
            }
            submitted = true;
            var document = documents.openForAdmission(key, cancelled);
            admissions.merge(document, 1, Integer::sum);
            var admission = new ProjectDocumentAdmission(this, observed, document);
            var state = document.snapshot();
            var diskText = state.conflict() ? state.externalText() : state.baseText();
            if (state.unavailable()
                    || !java.util.Objects.equals(
                            diskText,
                            p.studio.core.project.SourceText.editorText(observed.text()))) {
                releaseAdmission(admission);
                return new Problem("Source changed during opening");
            }
            return admission;
        } catch (IOException | RuntimeException failure) {
            if (!submitted && registered != null) installed.releaseInstalledDocument(registered);
            return new Problem("Document could not be opened");
        }
    }

    p.studio.api.automation.DocumentHandoff handoff(
            java.util.function.Function<
                            java.util.List<String>, java.util.concurrent.CompletionStage<Boolean>>
                    confirmConversion) {
        return new ProjectDocumentHandoff(bindings, documents, confirmConversion);
    }

    @Override
    public void setHandoffConversionConfirmation(
            java.util.function.Function<
                            java.util.List<String>, java.util.concurrent.CompletionStage<Boolean>>
                    confirmation) {
        handoffConfirmation =
                confirmation == null
                        ? _ -> java.util.concurrent.CompletableFuture.completedFuture(false)
                        : confirmation;
    }

    p.studio.api.automation.DocumentHandoff handoff() {
        return handoff(paths -> handoffConfirmation.apply(paths));
    }

    @Override
    public java.util.Optional<p.studio.api.session.ProjectDocumentRecovery> recovery() {
        return java.util.Optional.ofNullable(recovery);
    }

    void onSessionClose(Runnable action) {
        closeAction = java.util.Objects.requireNonNull(action);
    }

    void dispose() {
        highlightSubscriptions.values().forEach(Runnable::run);
        highlightSubscriptions.clear();
        highlightListeners.clear();
        closeAction.run();
    }

    java.util.List<Document> languageDocuments() {
        return bindings.stream()
                .filter(ProjectDocumentBinding::projectSource)
                .map(ProjectDocumentBinding::snapshot)
                .filter(Document::available)
                .filter(Document::bound)
                .sorted(java.util.Comparator.comparing(Document::id))
                .toList();
    }

    java.util.Optional<ProjectSourceReader.Origin> highlightOrigin(Document document) {
        return bindings.stream()
                .filter(binding -> binding.snapshot().binding().equals(document.binding()))
                .map(binding -> binding.sourceSnapshot().origin())
                .findFirst();
    }

    java.util.List<Document> highlightDocuments() {
        return bindings.stream()
                .map(ProjectDocumentBinding::snapshot)
                .filter(Document::available)
                .toList();
    }

    byte[] readHighlightProjectSource(String path) throws IOException {
        return documents.readSource("project", Path.of(path));
    }

    void refreshHighlightSources() throws IOException {
        documents.refreshSources();
    }

    void configureHighlightDocumentationIndices(java.util.Set<Path> indices) {
        documentationIndices = java.util.Set.copyOf(indices);
    }

    java.util.Map<String, p.vfs.api.VfsSnapshot> highlightSourceSnapshots() {
        var snapshots = new java.util.HashMap<>(documents.sourceSnapshots());
        snapshots.computeIfPresent(
                "project",
                (_, snapshot) -> highlightSourceVersions.project(snapshot, documentationIndices));
        return java.util.Map.copyOf(snapshots);
    }

    AutoCloseable observeHighlightSources(
            java.util.function.BiConsumer<String, p.vfs.api.VfsSnapshot> listener) {
        var observedProject = new HighlightProjectSourceVersions();
        var previous =
                new java.util.concurrent.atomic.AtomicReference<>(
                        documents.sourceSnapshots().get("project"));
        return documents.observeSources((origin, event) -> {
            if (!origin.equals("project")) {
                listener.accept(origin, event.snapshot());
                return;
            }
            var raw = event.snapshot();
            var old =
                    previous.getAndUpdate(
                            last -> last == null || last.revision() < raw.revision() ? raw : last);
            if (old != null && raw.revision() <= old.revision()) return;
            observedProject
                    .change(old, raw, documentationIndices)
                    .ifPresent(next -> listener.accept(origin, next));
        });
    }

    AutoCloseable observeHighlightDocuments(Runnable listener) {
        highlightListeners.add(listener);
        return () -> highlightListeners.remove(listener);
    }

    private void highlightChanged() {
        highlightListeners.forEach(listener -> {
            try {
                listener.run();
            } catch (RuntimeException ignored) {
                // One listener must not prevent document operations or other listeners.
            }
        });
    }

    private void trackBinding(ProjectDocumentBinding binding) {
        binding.onSourceChange(change -> {
            changeBindings(change);
            highlightChanged();
        });
        var observedStamp =
                new java.util.concurrent.atomic.AtomicLong(
                        DefaultDocumentSession.stateStamp(binding.textDocument()));
        highlightSubscriptions.put(
                binding,
                binding.observe(() -> {
                    long stamp = DefaultDocumentSession.stateStamp(binding.textDocument());
                    long previous = observedStamp.getAndAccumulate(stamp, Math::max);
                    if (stamp > previous) highlightChanged();
                }));
        binding.onClose(() -> removeBindings(java.util.List.of(binding)));
        changeBindings(() -> bindings.add(binding));
        highlightChanged();
    }

    ManualLease enterManual() {
        return manual.get();
    }

    java.util.List<ProjectDocumentBinding> recoveryBindings() {
        return java.util.List.copyOf(bindings);
    }

    void forgetClosedBindings() {
        var removed =
                bindings.stream()
                        .filter(binding -> {
                            var state = binding.textDocument().snapshot();
                            return state.closed() && !state.dirty();
                        })
                        .toList();
        removeBindings(removed);
    }

    void forgetBindings(java.util.Set<p.studio.document.api.TextDocument> documents) {
        removeBindings(
                bindings.stream()
                        .filter(binding -> documents.contains(binding.textDocument()))
                        .toList());
    }

    synchronized ProjectDocumentBinding attachRecovered(
            String id,
            ProjectSourceReader.Snapshot source,
            p.studio.document.api.TextDocument document) {
        for (var binding : bindings) if (binding.textDocument() == document) return binding;
        var removed =
                bindings.stream()
                        .filter(binding ->
                                binding.textDocument().snapshot().closed()
                                        && binding.snapshot().id().equals(id))
                        .toList();
        removeBindings(removed);
        var binding = new ProjectDocumentBinding(id, source, document, manual);
        binding.onFirstSave(draftPublication);
        trackBinding(binding);
        return binding;
    }

    private ProjectSourceReader.Snapshot admittedProjectSource(
            ProjectSourceReader.Request request, BooleanSupplier cancelled) {
        if (sourceReader == null || cancelled.getAsBoolean()) return null;
        try {
            var result = sourceReader.read(request, cancelled);
            if (!(result instanceof ProjectSourceReader.Snapshot source)
                    || source.origin() != ProjectSourceReader.Origin.PROJECT
                    || sourceFiles == null) return null;
            var local = sourceFiles.observeForEdit(source.path(), source.languageId(), cancelled);
            return source.equals(local.snapshot()) ? source : null;
        } catch (IOException | RuntimeException failure) {
            return null;
        }
    }

    @Override
    public boolean supportsWorkspaceEdits() {
        return resourceTransactions != null;
    }

    @Override
    public WorkspaceEditPreparation prepareWorkspaceEdit(
            WorkspaceEdit edit, BooleanSupplier cancelled) {
        return resourceTransactions == null
                ? new WorkspaceEditProblem("Resource transactions are unavailable")
                : resourceTransactions.prepare(edit, cancelled);
    }

    @Override
    public WorkspaceEditPreparation prepareSingleDocumentWorkspaceEdit(
            Document target,
            WorkspaceFileEdit edit,
            WorkspaceEditValidation validation,
            BooleanSupplier cancelled) {
        var current = languageDocuments();
        if (!edit.path().equals(target.path())
                || !edit.text().equals(target.text())
                || !current.contains(target))
            return new WorkspaceEditProblem("The editor document changed");
        return prepareWorkspaceEdit(
                new WorkspaceEdit(current, java.util.List.of(edit), validation), cancelled);
    }

    @Override
    public WorkspaceEditResult applyWorkspaceEdit(
            WorkspaceEditPreview preview, BooleanSupplier cancelled) {
        return resourceTransactions == null
                ? ProjectDocuments.super.applyWorkspaceEdit(preview, cancelled)
                : resourceTransactions.publishOpenEdit(preview, cancelled);
    }

    ProjectRenamePublication publishSemanticRename(
            WorkspaceEditPreview preview, BooleanSupplier cancelled) {
        return resourceTransactions == null
                ? new ProjectRenamePublication(
                        new WorkspaceEditResult(
                                WorkspaceEditStatus.UNSUPPORTED,
                                "Rename unavailable",
                                java.util.List.of()),
                        null)
                : resourceTransactions.publishRename(preview, cancelled);
    }

    ProjectRenamePublication replaySemanticRename(
            ProjectRenameCommand original,
            ProjectRenameCommand current,
            boolean redo,
            BooleanSupplier cancelled) {
        var edits = new java.util.ArrayList<WorkspaceFileEdit>();
        var snapshots = languageDocuments();
        for (var entry : current.entries()) {
            var initial =
                    original.entries().stream()
                            .filter(item -> item.path().equals(entry.path()))
                            .findFirst()
                            .orElseThrow();
            var before =
                    entry.editor() == null
                            ? p.studio.core.project.SourceText.editorText(
                                    entry.afterFile().snapshot().text())
                            : entry.editor().snapshot().text();
            if (entry.editor() != null) {
                var state = entry.editor().snapshot();
                if (!state.sourceId().equals(entry.afterDocument().sourceId())
                        || (state.revision() != entry.afterDocument().revision()
                                && !(entry.afterDocument().dirty()
                                        && !state.dirty()
                                        && state.revision()
                                                == entry.afterDocument().revision() + 1))
                        || !state.text().equals(entry.afterDocument().text()))
                    return new ProjectRenamePublication(
                            new WorkspaceEditResult(
                                    WorkspaceEditStatus.STALE,
                                    "Document changed",
                                    java.util.List.of()),
                            null);
            }
            var desired =
                    entry.editor() == null
                            ? p.studio.core.project.SourceText.editorText(
                                    (redo ? initial.afterFile() : initial.beforeFile())
                                            .snapshot()
                                            .text())
                            : (redo ? initial.afterDocument() : initial.beforeDocument()).text();
            edits.add(
                    new WorkspaceFileEdit(
                            entry.path(),
                            before,
                            java.util.List.of(new WorkspaceTextEdit(0, before.length(), desired))));
        }
        var preparation =
                resourceTransactions.prepare(
                        new WorkspaceEdit(snapshots, edits, java.util.List.of(), ignored -> true),
                        cancelled);
        if (!(preparation instanceof ProjectResourcePlan plan))
            return new ProjectRenamePublication(
                    new WorkspaceEditResult(
                            WorkspaceEditStatus.STALE, "Workspace changed", java.util.List.of()),
                    null);
        for (var target : plan.targets()) {
            var expected =
                    current.entries().stream()
                            .filter(entry -> entry.path().equals(target.edit().path()))
                            .findFirst()
                            .orElseThrow();
            if (target.binding() != expected.editor()
                    || (expected.afterDocument() != null
                            && (target.before() == null
                                    || !expected.afterDocument()
                                            .text()
                                            .equals(target.before().text()))))
                return new ProjectRenamePublication(
                        new WorkspaceEditResult(
                                WorkspaceEditStatus.STALE,
                                "Workspace changed",
                                java.util.List.of()),
                        null);
        }
        return resourceTransactions.publishRename(plan, cancelled);
    }

    @Override
    public WorkspaceEditResult publishResourceEdit(
            WorkspaceEditPreview preview,
            p.studio.api.session.ResourceEditContext context,
            BooleanSupplier cancelled,
            Runnable publication) {
        return resourceTransactions == null
                ? ProjectDocuments.super.publishResourceEdit(
                        preview, context, cancelled, publication)
                : resourceTransactions.publish(preview, context, cancelled, publication);
    }

    @Override
    public synchronized MovePreparation prepareMove(
            ProjectSourceReader.Request request, String destination, BooleanSupplier cancelled) {
        if (fileMove == null)
            return ProjectDocuments.super.prepareMove(request, destination, cancelled);
        if (request instanceof ProjectSourceReader.SolutionSource) {
            var observed = admittedProjectSource(request, cancelled);
            if (observed == null) return new MoveProblem("Select a writable project source");
            var result =
                    prepareMove(
                            new ProjectSourceReader.FileEntry(observed.path()),
                            destination,
                            cancelled);
            return result instanceof MovePreview preview
                    ? new ProjectTranslatedMovePreview(this, request, observed, preview)
                    : result;
        }
        if (!(request instanceof ProjectSourceReader.FileEntry file))
            return new MoveProblem("Select a writable project source");
        try (var _ = manual.get()) {
            var alias = ProjectDocuments.destinationAliasKey(file.relativePath());
            for (var binding : bindings) {
                var current = binding.snapshot();
                if (current.path() != null
                        && ProjectDocuments.destinationAliasKey(current.path()).equals(alias))
                    return fileMove.prepareOpen(file, destination, binding, cancelled);
            }
            return fileMove.prepare(request, destination, cancelled);
        } catch (RuntimeException failure) {
            return new MoveProblem("Moving files is unavailable");
        }
    }

    @Override
    public synchronized FileResult move(MovePreview preview, BooleanSupplier cancelled) {
        if (fileMove == null) return ProjectDocuments.super.move(preview, cancelled);
        if (preview instanceof ProjectTranslatedMovePreview translated) {
            if (translated.owner() != this) return ProjectDocuments.super.move(preview, cancelled);
            return move(
                    translated.delegate(),
                    () ->
                            cancelled.getAsBoolean()
                                    || !translated
                                            .observed()
                                            .equals(
                                                    sourceReader.read(
                                                            translated.request(), cancelled)));
        }
        try (var _ = manual.get()) {
            return fileMove.move(preview, cancelled);
        }
    }

    @Override
    public synchronized DeletePreparation prepareDelete(
            ProjectSourceReader.Request request, BooleanSupplier cancelled) {
        if (fileDeletion == null) return ProjectDocuments.super.prepareDelete(request, cancelled);
        if (request instanceof ProjectSourceReader.SolutionSource) {
            var observed = admittedProjectSource(request, cancelled);
            if (observed == null) return new DeleteProblem("Select a writable project source");
            var result =
                    prepareDelete(new ProjectSourceReader.FileEntry(observed.path()), cancelled);
            return result instanceof DeletePreview preview
                    ? new ProjectTranslatedDeletePreview(this, request, observed, preview)
                    : result;
        }
        if (!(request instanceof ProjectSourceReader.FileEntry file))
            return new DeleteProblem("Select a writable project source");
        try (var _ = manual.get()) {
            var alias = ProjectDocuments.destinationAliasKey(file.relativePath());
            for (var binding : bindings) {
                var current = binding.snapshot();
                if (current.path() != null
                        && ProjectDocuments.destinationAliasKey(current.path()).equals(alias))
                    return fileDeletion.prepareOpen(file, binding, cancelled);
            }
            p.studio.document.api.TextDocument admitted = null;
            for (var document : admissions.keySet()) {
                var state = document.snapshot();
                if (!state.closed()
                        && state.key().origin().equals("project")
                        && ProjectDocuments.destinationAliasKey(state.key().path().toString())
                                .equals(alias)) {
                    if (admitted != null && admitted != document)
                        return new DeleteProblem("Multiple prepared documents refer to the source");
                    admitted = document;
                }
            }
            if (admitted != null) {
                var state = admitted.snapshot();
                if (state.dirty() || state.uncertain() || state.unavailable())
                    return new DeleteProblem("The prepared document cannot be discarded");
                try {
                    var original =
                            sourceFiles.observeForDelete(file.relativePath(), "text", cancelled);
                    return new ProjectAdmissionDeletePlan(
                            this,
                            admitted,
                            original,
                            new java.util.concurrent.atomic.AtomicBoolean());
                } catch (IOException failure) {
                    return new DeleteProblem("File could not be verified");
                }
            }
            return fileDeletion.prepare(request, cancelled);
        } catch (RuntimeException failure) {
            return new DeleteProblem("File deletion is unavailable");
        }
    }

    @Override
    public synchronized FileResult delete(DeletePreview preview, BooleanSupplier cancelled) {
        if (fileDeletion == null) return ProjectDocuments.super.delete(preview, cancelled);
        if (preview instanceof ProjectTranslatedDeletePreview translated) {
            if (translated.owner() != this)
                return ProjectDocuments.super.delete(preview, cancelled);
            return delete(
                    translated.delegate(),
                    () ->
                            cancelled.getAsBoolean()
                                    || !translated
                                            .observed()
                                            .equals(
                                                    sourceReader.read(
                                                            translated.request(), cancelled)));
        }
        try (var _ = manual.get()) {
            if (preview instanceof ProjectAdmissionDeletePlan admission)
                return deletePreparedAdmission(admission, cancelled);
            var result = fileDeletion.delete(preview, cancelled);
            forgetClosedBindings();
            return result;
        }
    }

    private FileResult deletePreparedAdmission(
            ProjectAdmissionDeletePlan plan, BooleanSupplier cancelled) {
        if (plan.owner() != this || !plan.claimed().compareAndSet(false, true))
            return admissionDeleteResult(SaveStatus.STALE, plan, "Delete preview expired");
        if (cancelled.getAsBoolean())
            return admissionDeleteResult(SaveStatus.CANCELLED, plan, "Delete cancelled");
        var document = plan.document();
        var state = document.snapshot();
        if (!admissions.containsKey(document)
                || state.closed()
                || bindings.stream().anyMatch(binding -> binding.textDocument() == document))
            return admissionDeleteResult(SaveStatus.STALE, plan, "Prepared source changed");
        if (state.dirty() || state.uncertain() || state.unavailable())
            return admissionDeleteResult(
                    SaveStatus.CONFLICT, plan, "Prepared source cannot be discarded");
        try {
            var observed = sourceFiles.observeForDelete(plan.path(), "text", cancelled);
            if (!p.studio.core.project.ProjectSourceFileReader.sameBaseline(
                            plan.original().source(), observed.source())
                    || !p.studio.core.project.ProjectSourceFileReader.sameMoveMetadata(
                            plan.original(), observed))
                return admissionDeleteResult(
                        SaveStatus.CONFLICT, plan, "File changed during confirmation");
            if (cancelled.getAsBoolean())
                return admissionDeleteResult(SaveStatus.CANCELLED, plan, "Delete cancelled");
            document.close();
            admissions.remove(document);
            return fileDeletion.delete(
                    new ProjectFileDeletionPlan(fileDeletion, plan.original()), cancelled);
        } catch (IOException | RuntimeException failure) {
            return admissionDeleteResult(
                    SaveStatus.FAILED, plan, "Prepared source could not be deleted");
        }
    }

    private static FileResult admissionDeleteResult(
            SaveStatus status, ProjectAdmissionDeletePlan plan, String message) {
        return new FileResult(
                status,
                message,
                FileEffect.NONE,
                plan.path(),
                plan.sourceId(),
                java.util.Optional.empty());
    }

    @Override
    public synchronized FileResult create(
            String relativePath, String text, BooleanSupplier cancelled) {
        if (fileCreation == null)
            return ProjectDocuments.super.create(relativePath, text, cancelled);
        try (var _ = manual.get()) {
            return fileCreation.create(relativePath, text, cancelled);
        }
    }

    @Override
    public synchronized FileResult undo(FileUndo undo, BooleanSupplier cancelled) {
        if (fileCreation == null) return ProjectDocuments.super.undo(undo, cancelled);
        try (var _ = manual.get()) {
            if ((undo instanceof ProjectFileMoveUndo || undo instanceof ProjectOpenMoveUndo)
                    && fileMove != null) return fileMove.undo(undo, cancelled);
            if (undo instanceof ProjectFileDeletionUndo && fileDeletion != null)
                return fileDeletion.undo(undo, cancelled);
            return fileCreation.undo(
                    undo, () -> bindings.isEmpty() && admissions.isEmpty(), cancelled);
        }
    }

    @Override
    public java.util.List<FileIntentReview> reviewFileIntents(BooleanSupplier cancelled)
            throws IOException {
        var reviews = new java.util.ArrayList<FileIntentReview>();
        if (fileMove != null) reviews.addAll(fileMove.pendingReviews());
        if (fileCreation != null) {
            for (var review : fileCreation.review(cancelled)) {
                boolean covered =
                        review.operation().equals("move")
                                && reviews.stream()
                                        .anyMatch(pending ->
                                                (pending.operation().equals("adopt-move")
                                                                || pending.operation()
                                                                        .equals("resolve-no-move"))
                                                        && pending.path().equals(review.path()));
                if (!covered) reviews.add(review);
            }
        }
        return java.util.List.copyOf(reviews);
    }

    @Override
    public WorkspaceEditResult retryResourceAdoption(
            java.util.UUID transactionId, BooleanSupplier cancelled) {
        return resourceTransactions == null
                ? ProjectDocuments.super.retryResourceAdoption(transactionId, cancelled)
                : resourceTransactions.retry(transactionId, cancelled);
    }

    @Override
    public synchronized FileResult resolveFileRelocation(
            FileIntentReview review, BooleanSupplier cancelled) {
        if (fileMove == null
                || !(review instanceof ProjectFileIntentReview concrete)
                || !concrete.operation().equals("move"))
            return ProjectDocuments.super.resolveFileRelocation(review, cancelled);
        try (var _ = manual.get()) {
            ProjectDocumentBinding selected = null;
            var sourceAlias = ProjectDocuments.destinationAliasKey(review.path());
            var destinationAlias =
                    review.destinationPath().map(ProjectDocuments::destinationAliasKey).orElse("");
            for (var binding : bindings) {
                var path = binding.snapshot().path();
                if (path == null) continue;
                var alias = ProjectDocuments.destinationAliasKey(path);
                if (alias.equals(sourceAlias) || alias.equals(destinationAlias)) {
                    if (selected != null && selected != binding)
                        return new FileResult(
                                SaveStatus.CONFLICT,
                                "Multiple open documents",
                                FileEffect.NONE,
                                "",
                                "",
                                java.util.Optional.empty());
                    selected = binding;
                }
            }
            return fileMove.resolveReviewed(concrete, selected, cancelled);
        }
    }

    @Override
    public synchronized FileResult retryFileRelocation(
            String previousPath, BooleanSupplier cancelled) {
        if (fileMove == null)
            return ProjectDocuments.super.retryFileRelocation(previousPath, cancelled);
        try (var _ = manual.get()) {
            return fileMove.retryAdoption(previousPath, cancelled);
        }
    }

    @Override
    public synchronized boolean resolveFileIntent(
            FileIntentReview review, BooleanSupplier cancelled) {
        if (fileCreation == null) return false;
        if (review instanceof ProjectResourceIntentReview resource)
            return resourceTransactions != null
                    && resourceTransactions.resolveReviewed(resource, cancelled);
        try (var _ = manual.get()) {
            if (!fileCreation.resolve(review, cancelled)) return false;
            if (review.operation().equals("delete")) {
                var alias = ProjectDocuments.destinationAliasKey(review.path());
                for (var binding : bindings) {
                    var current = binding.snapshot();
                    if (current.path() != null
                            && ProjectDocuments.destinationAliasKey(current.path()).equals(alias)
                            && documents.relocationPending(binding.textDocument()))
                        documents.cancelRelocation(binding.textDocument());
                }
            }
            return true;
        }
    }

    @Override
    public synchronized Editor createDraft() {
        try (var _ = manual.get()) {
            var document = documents.newDraft("project");
            var id = document.snapshot().key().path().toString();
            var source =
                    new ProjectSourceReader.Snapshot(
                            id,
                            "",
                            ProjectSourceReader.Origin.PROJECT,
                            draftLanguage,
                            "",
                            new ProjectSourceReader.Format(
                                    false, ProjectSourceReader.LineEndings.LF, false, "", 0));
            var binding = new ProjectDocumentBinding(source, document, manual);
            binding.onFirstSave(draftPublication);
            trackBinding(binding);
            return binding;
        }
    }

    synchronized void releaseAdmission(ProjectDocumentAdmission admission) {
        if (admission.owner() != this || admission.released()) return;
        admission.released(true);
        var document = admission.document();
        var count = admissions.get(document);
        if (count != null) {
            if (count == 1) admissions.remove(document);
            else admissions.put(document, count - 1);
        }
        if (!admissions.containsKey(document)
                && bindings.stream().noneMatch(binding -> binding.textDocument() == document)
                && !document.snapshot().closed()) document.close();
    }

    @Override
    public synchronized Editor open(Prepared prepared) {
        try (var _ = manual.get()) {
            if (!(prepared instanceof ProjectDocumentAdmission admission)
                    || admission.owner() != this)
                throw new IllegalArgumentException("Invalid document admission");
            forgetClosedBindings();
            for (var existing : bindings) {
                if (existing.textDocument() == admission.document()) {
                    releaseAdmission(admission);
                    return existing;
                }
            }
            if (admission.released())
                throw new IllegalStateException("Document admission is released");
            if (admission.document().snapshot().closed())
                throw new IllegalStateException("Document admission is closed");
            var removed =
                    bindings.stream()
                            .filter(binding -> {
                                var state = binding.textDocument().snapshot();
                                return state.closed()
                                        && binding.snapshot().id().equals(admission.source().id());
                            })
                            .toList();
            removeBindings(removed);
            var binding =
                    new ProjectDocumentBinding(admission.source(), admission.document(), manual);
            binding.onFirstSave(draftPublication);
            trackBinding(binding);
            releaseAdmission(admission);
            return binding;
        }
    }
}
