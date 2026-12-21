package p.studio.core.session;

import java.io.IOException;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import p.studio.api.automation.ManualLease;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ProjectDocuments.Document;
import p.studio.api.session.ProjectDocuments.SaveResult;
import p.studio.api.session.ProjectDocuments.SaveStatus;
import p.studio.document.api.TextDocument;

final class ProjectDocumentBinding implements ProjectDocuments.Editor {
    private volatile ProjectSourceReader.Snapshot source;
    private final String id;
    private final TextDocument document;
    private final UUID binding = UUID.randomUUID();
    private final Supplier<ManualLease> manual;
    private Runnable onClose = () -> {};
    private java.util.function.Consumer<Runnable> sourceChange = Runnable::run;
    private ProjectDraftPublication firstSave;
    private volatile long reviewedConflictRevision = -1;

    void onFirstSave(ProjectDraftPublication action) {
        firstSave = action;
    }

    void bindSource(ProjectSourceReader.Snapshot source) {
        if (java.util.Objects.equals(this.source, source)) return;
        sourceChange.accept(() -> this.source = source);
    }

    void onSourceChange(java.util.function.Consumer<Runnable> action) {
        sourceChange = action;
    }

    ProjectDocumentBinding(
            ProjectSourceReader.Snapshot source,
            TextDocument document,
            Supplier<ManualLease> manual) {
        this(source.id(), source, document, manual);
    }

    ProjectDocumentBinding(
            String id,
            ProjectSourceReader.Snapshot source,
            TextDocument document,
            Supplier<ManualLease> manual) {
        this.manual = manual;
        this.source = source;
        this.id = id;
        this.document = document;
    }

    void onClose(Runnable action) {
        this.onClose = action;
    }

    ProjectSourceReader.Snapshot sourceSnapshot() {
        return source;
    }

    boolean projectSource() {
        return source.origin() == ProjectSourceReader.Origin.PROJECT;
    }

    TextDocument textDocument() {
        return document;
    }

    UUID bindingId() {
        return binding;
    }

    @Override
    public Document snapshot() {
        return translate(document.snapshot());
    }

    private Document translate(p.studio.document.api.DocumentSnapshot state) {
        var unbound = state.key().origin().equals("draft");
        return new Document(
                id,
                unbound
                        ? null
                        : source.origin() == ProjectSourceReader.Origin.PROJECT
                                ? state.key().path().toString()
                                : source.path(),
                source.languageId(),
                binding,
                Math.toIntExact(state.revision()),
                state.text(),
                state.dirty(),
                !state.closed(),
                unbound ? null : source.id());
    }

    @Override
    public java.util.Optional<p.studio.api.session.ProjectDocumentRecovery.Conflict>
            recoveryConflict() {
        var state = document.snapshot();
        if (!state.conflict() && !(state.unavailable() && state.dirty()))
            return java.util.Optional.empty();
        return java.util.Optional.of(
                new p.studio.api.session.ProjectDocumentRecovery.Conflict(
                        source.path(),
                        state.baseText(),
                        java.util.Optional.ofNullable(state.externalText())));
    }

    @Override
    public boolean resolveDiskConflict(
            int expectedRevision, boolean loadDisk, BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) return false;
        try (var lease = manual.get()) {
            return document.resolve(
                    expectedRevision,
                    loadDisk
                            ? p.studio.document.api.ConflictResolution.LOAD_EXTERNAL
                            : p.studio.document.api.ConflictResolution.KEEP_LOCAL);
        } catch (IOException | RuntimeException failure) {
            return false;
        }
    }

    @Override
    public java.util.Optional<p.studio.api.session.ProjectTextObservation> observeTextChanges(
            java.util.function.Consumer<p.studio.api.session.ProjectTextChange> listener) {
        var observation =
                document.observeChangesWithSnapshot(change ->
                        listener.accept(
                                new p.studio.api.session.ProjectTextChange(
                                        binding,
                                        change.previousRevision(),
                                        change.revision(),
                                        change.offset(),
                                        change.removedText(),
                                        change.insertedText(),
                                        change.reset())));
        return java.util.Optional.of(
                new p.studio.api.session.ProjectTextObservation(
                        translate(observation.snapshot()), observation.subscription()::close));
    }

    @Override
    public Runnable observe(Runnable listener) {
        var subscription = document.observe(ignored -> listener.run());
        return subscription::close;
    }

    @Override
    public Document replace(int revision, int start, int end, String inserted) {
        try (var lease = manual.get()) {
            var state = document.snapshot();
            if (state.revision() != revision) return snapshot();
            var text = state.text();
            document.replace(revision, text.substring(0, start) + inserted + text.substring(end));
            return snapshot();
        } catch (IOException failure) {
            throw new IllegalStateException("Document edit failed", failure);
        }
    }

    @Override
    public java.util.Optional<String> pendingDestination() {
        return document.pendingCopyDestination().map(java.nio.file.Path::toString);
    }

    @Override
    public boolean sourceUnavailable() {
        return document.snapshot().unavailable();
    }

    @Override
    public boolean editingBlocked() {
        return document.editingBlocked();
    }

    @Override
    public boolean conversionRequired() {
        return document.snapshot().conversionRequired();
    }

    @Override
    public SaveResult save(int revision, BooleanSupplier cancelled) {
        return save(revision, false, cancelled);
    }

    @Override
    public SaveResult save(int revision, boolean approveConversion, BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) return new SaveResult(SaveStatus.CANCELLED, "Save cancelled");
        if (document.snapshot().key().origin().equals("draft"))
            return new SaveResult(SaveStatus.DESTINATION_REQUIRED, "Choose a destination");
        if (document.snapshot().revision() != revision)
            return new SaveResult(SaveStatus.STALE, "Document changed");
        try (var lease = manual.get()) {
            return switch (document.save(revision, approveConversion)) {
                case SAVED -> new SaveResult(SaveStatus.SAVED, "Saved");
                case CLEAN -> new SaveResult(SaveStatus.UNCHANGED, "Unchanged");
                case CONFLICT -> new SaveResult(SaveStatus.CONFLICT, "Disk content changed");
                case UNCERTAIN ->
                        new SaveResult(SaveStatus.UNCERTAIN, "Publication requires reconciliation");
                default ->
                        new SaveResult(
                                SaveStatus.UNSUPPORTED,
                                "Save requires confirmation or is unavailable");
            };
        } catch (IOException failure) {
            return new SaveResult(SaveStatus.FAILED, "Save failed");
        }
    }

    @Override
    public boolean reviewRecoveryConflict(int expectedRevision) {
        var state = document.snapshot();
        boolean accepted =
                (state.conflict() || (state.unavailable() && state.dirty()))
                        && state.revision() == expectedRevision
                        && !state.uncertain();
        if (accepted) reviewedConflictRevision = expectedRevision;
        return accepted;
    }

    @Override
    public SaveResult saveAs(int revision, String relativePath, BooleanSupplier cancelled) {
        return saveAs(revision, relativePath, false, cancelled);
    }

    @Override
    public SaveResult saveAs(
            int revision,
            String relativePath,
            boolean approveConversion,
            BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) return new SaveResult(SaveStatus.CANCELLED, "Save cancelled");
        try (var lease = manual.get()) {
            var state = document.snapshot();
            if (firstSave != null && !state.readOnly()) {
                if ((state.conflict() || (state.unavailable() && state.dirty()))
                        && reviewedConflictRevision != revision)
                    return new SaveResult(
                            SaveStatus.CONFLICT,
                            "Review the recovery conflict before saving a copy");
                return firstSave.save(this, revision, relativePath, approveConversion, cancelled);
            }
            if (state.key().origin().equals("draft"))
                return new SaveResult(SaveStatus.UNSUPPORTED, "Draft publication is unavailable");
            var result =
                    document.saveCopy(
                            revision,
                            new p.studio.document.api.DocumentKey(
                                    "project", java.nio.file.Path.of(relativePath)),
                            approveConversion);
            return switch (result) {
                case SAVED -> new SaveResult(SaveStatus.SAVED, "Copy saved");
                case CONFLICT -> new SaveResult(SaveStatus.CONFLICT, "Destination is unavailable");
                case UNCERTAIN ->
                        new SaveResult(
                                SaveStatus.UNCERTAIN, "Copy publication requires reconciliation");
                default ->
                        new SaveResult(
                                SaveStatus.UNSUPPORTED,
                                "Copy requires confirmation or is unavailable");
            };
        } catch (IOException | RuntimeException failure) {
            return new SaveResult(SaveStatus.FAILED, "Copy failed");
        }
    }

    @Override
    public boolean close(int revision, boolean discard) {
        try (var lease = manual.get()) {
            var state = document.snapshot();
            if (state.uncertain() || state.revision() != revision || (state.dirty() && !discard))
                return false;
            if (discard && state.dirty()) document.discard();
            document.close();
            onClose.run();
            return true;
        } catch (IOException | RuntimeException failure) {
            return false;
        }
    }
}
