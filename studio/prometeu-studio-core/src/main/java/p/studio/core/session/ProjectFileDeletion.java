package p.studio.core.session;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.ProjectDocumentRecovery.Layout;
import p.studio.api.session.ProjectDocuments;
import p.studio.core.project.ProjectSourceFileReader;
import p.studio.document.api.DocumentKey;
import p.studio.document.impl.DefaultDocumentSession;
import p.studio.document.impl.TransactionalRecoveryStore;

/** Guarded deletion for files with no admitted document. */
final class ProjectFileDeletion {
    private final DefaultDocumentSession documents;
    private final TransactionalRecoveryStore recovery;
    private final ProjectSourceFileReader files;

    ProjectFileDeletion(
            DefaultDocumentSession documents,
            TransactionalRecoveryStore recovery,
            ProjectSourceFileReader files) {
        this.documents = documents;
        this.recovery = recovery;
        this.files = files;
    }

    synchronized ProjectDocuments.DeletePreparation prepare(
            ProjectSourceReader.Request request, BooleanSupplier cancelled) {
        if (!(request instanceof ProjectSourceReader.FileEntry file))
            return new ProjectDocuments.DeleteProblem("Select a project file");
        try {
            var original = files.observeForDelete(file.relativePath(), "text", cancelled);
            if (documents.hasOpen(new DocumentKey("project", Path.of(file.relativePath()))))
                return new ProjectDocuments.DeleteProblem("Close the open document first");
            return new ProjectFileDeletionPlan(this, original);
        } catch (IOException | RuntimeException failure) {
            return new ProjectDocuments.DeleteProblem("File could not be verified");
        }
    }

    synchronized ProjectDocuments.DeletePreparation prepareOpen(
            ProjectSourceReader.FileEntry file,
            ProjectDocumentBinding binding,
            BooleanSupplier cancelled) {
        try {
            var original = files.observeForDelete(file.relativePath(), "text", cancelled);
            var document = binding.snapshot();
            if (!document.available()
                    || !original.source().snapshot().id().equals(document.sourceId()))
                return new ProjectDocuments.DeleteProblem("The open document changed");
            return new ProjectOpenDeletePlan(
                    this, original, binding, document.revision(), document.dirty());
        } catch (IOException | RuntimeException failure) {
            return new ProjectDocuments.DeleteProblem("File could not be verified");
        }
    }

    private ProjectDocuments.FileResult deleteOpen(
            ProjectOpenDeletePlan plan, BooleanSupplier cancelled) {
        var path = plan.path();
        var id = plan.sourceId();
        var binding = plan.binding();
        var document = binding.textDocument();
        var key = new DocumentKey("project", Path.of(path));
        var result = new ProjectDocuments.FileResult[1];
        try {
            if (plan.dirty())
                return result(
                        ProjectDocuments.SaveStatus.CONFLICT,
                        path,
                        id,
                        ProjectDocuments.FileEffect.NONE,
                        null);
            documents.checkpoint(
                    Map.of(document, (long) plan.revision()),
                    () -> {
                        var state = document.snapshot();
                        if (cancelled.getAsBoolean()
                                || state.dirty()
                                || state.conflict()
                                || state.uncertain()
                                || state.unavailable()
                                || state.closed()) {
                            result[0] =
                                    result(
                                            ProjectDocuments.SaveStatus.CONFLICT,
                                            path,
                                            id,
                                            ProjectDocuments.FileEffect.NONE,
                                            null);
                            return;
                        }
                        var current = files.observeForDelete(path, "text", cancelled);
                        if (!ProjectSourceFileReader.sameBaseline(
                                        plan.original().source(), current.source())
                                || !ProjectSourceFileReader.sameMoveMetadata(
                                        plan.original(), current)) {
                            result[0] =
                                    result(
                                            ProjectDocuments.SaveStatus.CONFLICT,
                                            path,
                                            id,
                                            ProjectDocuments.FileEffect.NONE,
                                            null);
                            return;
                        }
                        var layoutSnapshot = recovery.snapshot();
                        var layout = RecoveryLayoutCodec.decodeLayout(layoutSnapshot.layout());
                        var remaining =
                                layout.tabs().stream()
                                        .filter(tab -> !tab.id().equals(binding.snapshot().id()))
                                        .toList();
                        if (remaining.size() == layout.tabs().size())
                            throw new IOException("Open tab is not durable");
                        var active =
                                Objects.equals(layout.activeId(), binding.snapshot().id())
                                        ? null
                                        : layout.activeId();
                        var next = RecoveryLayoutCodec.encodeLayout(new Layout(remaining, active));
                        var token = documents.recoveryToken(key);
                        var undo = new ProjectFileDeletionUndo(this, plan.original());
                        var removed = new ProjectSourceFileReader.Removal[1];
                        var called = new boolean[1];
                        documents.beginRelocation(document);
                        try {
                            var committed =
                                    recovery.publishFileIntentAndTransition(
                                            ("delete\n" + path).getBytes(StandardCharsets.UTF_8),
                                            () -> {
                                                called[0] = true;
                                                removed[0] =
                                                        files.delete(plan.original(), cancelled);
                                                return removed[0]
                                                        == ProjectSourceFileReader.Removal.REMOVED;
                                            },
                                            layoutSnapshot.revision(),
                                            layoutSnapshot.layout(),
                                            next,
                                            key,
                                            token,
                                            null);
                            if (committed.isEmpty()) {
                                if (!called[0]) documents.cancelRelocation(document);
                                result[0] =
                                        result(
                                                !called[0]
                                                        ? ProjectDocuments.SaveStatus.STALE
                                                        : ProjectDocuments.SaveStatus.UNCERTAIN,
                                                path,
                                                id,
                                                removed[0] == null
                                                        ? ProjectDocuments.FileEffect.NONE
                                                        : ProjectDocuments.FileEffect.DELETED,
                                                removed[0] == null ? null : undo);
                                return;
                            }
                            documents.forgetRecoveryToken(key);
                            document.close();
                            result[0] =
                                    result(
                                            ProjectDocuments.SaveStatus.SAVED,
                                            path,
                                            id,
                                            ProjectDocuments.FileEffect.DELETED,
                                            undo);
                        } catch (IOException | RuntimeException failure) {
                            if (!called[0]) documents.cancelRelocation(document);
                            result[0] =
                                    result(
                                            ProjectDocuments.SaveStatus.UNCERTAIN,
                                            path,
                                            id,
                                            removed[0] == null
                                                    ? ProjectDocuments.FileEffect.NONE
                                                    : ProjectDocuments.FileEffect.DELETED,
                                            removed[0] == null ? null : undo);
                        }
                    });
            return result[0] == null
                    ? result(
                            ProjectDocuments.SaveStatus.STALE,
                            path,
                            id,
                            ProjectDocuments.FileEffect.NONE,
                            null)
                    : result[0];
        } catch (IOException | RuntimeException failure) {
            return result(
                    ProjectDocuments.SaveStatus.FAILED,
                    path,
                    id,
                    ProjectDocuments.FileEffect.NONE,
                    null);
        }
    }

    synchronized ProjectDocuments.FileResult delete(
            ProjectDocuments.DeletePreview preview, BooleanSupplier cancelled) {
        if (preview instanceof ProjectOpenDeletePlan open && open.owner() == this)
            return deleteOpen(open, cancelled);
        if (!(preview instanceof ProjectFileDeletionPlan plan) || plan.owner() != this)
            return result(
                    ProjectDocuments.SaveStatus.STALE,
                    "",
                    "",
                    ProjectDocuments.FileEffect.NONE,
                    null);
        var source = plan.original();
        var path = plan.path();
        var id = plan.sourceId();
        try {
            var result = new ProjectDocuments.FileResult[1];
            documents.checkpoint(
                    Map.of(),
                    () -> {
                        if (cancelled.getAsBoolean()) {
                            result[0] =
                                    result(
                                            ProjectDocuments.SaveStatus.CANCELLED,
                                            path,
                                            id,
                                            ProjectDocuments.FileEffect.NONE,
                                            null);
                            return;
                        }
                        if (documents.hasOpen(new DocumentKey("project", Path.of(path)))) {
                            result[0] =
                                    result(
                                            ProjectDocuments.SaveStatus.BUSY,
                                            path,
                                            id,
                                            ProjectDocuments.FileEffect.NONE,
                                            null);
                            return;
                        }
                        var current = files.observeForDelete(path, "text", cancelled);
                        if (!ProjectSourceFileReader.sameBaseline(source.source(), current.source())
                                || !ProjectSourceFileReader.sameMoveMetadata(source, current)) {
                            result[0] =
                                    result(
                                            ProjectDocuments.SaveStatus.CONFLICT,
                                            path,
                                            id,
                                            ProjectDocuments.FileEffect.NONE,
                                            null);
                            return;
                        }
                        var removed = new ProjectSourceFileReader.Removal[1];
                        var undo = new ProjectFileDeletionUndo(this, source);
                        try {
                            boolean verified =
                                    recovery.publishFileIntent(
                                            ("delete\n" + path).getBytes(StandardCharsets.UTF_8),
                                            () -> {
                                                removed[0] = files.delete(source, cancelled);
                                                return removed[0]
                                                        == ProjectSourceFileReader.Removal.REMOVED;
                                            });
                            result[0] =
                                    result(
                                            verified
                                                    ? ProjectDocuments.SaveStatus.SAVED
                                                    : ProjectDocuments.SaveStatus.UNCERTAIN,
                                            path,
                                            id,
                                            ProjectDocuments.FileEffect.DELETED,
                                            undo);
                        } catch (IOException | RuntimeException failure) {
                            result[0] =
                                    result(
                                            ProjectDocuments.SaveStatus.UNCERTAIN,
                                            path,
                                            id,
                                            removed[0] == null
                                                    ? ProjectDocuments.FileEffect.NONE
                                                    : ProjectDocuments.FileEffect.DELETED,
                                            removed[0] == null ? null : undo);
                        }
                    });
            return result[0] == null
                    ? result(
                            ProjectDocuments.SaveStatus.BUSY,
                            path,
                            id,
                            ProjectDocuments.FileEffect.NONE,
                            null)
                    : result[0];
        } catch (IOException | RuntimeException failure) {
            return result(
                    ProjectDocuments.SaveStatus.FAILED,
                    path,
                    id,
                    ProjectDocuments.FileEffect.NONE,
                    null);
        }
    }

    synchronized ProjectDocuments.FileResult undo(
            ProjectDocuments.FileUndo token, BooleanSupplier cancelled) {
        if (!(token instanceof ProjectFileDeletionUndo undo) || undo.owner != this || undo.used)
            return result(
                    ProjectDocuments.SaveStatus.STALE,
                    "",
                    "",
                    ProjectDocuments.FileEffect.NONE,
                    null);
        var source = undo.source.source().snapshot();
        var path = source.path();
        var id = source.id();
        try {
            var result = new ProjectDocuments.FileResult[1];
            documents.checkpoint(
                    Map.of(),
                    () -> {
                        if (cancelled.getAsBoolean()) {
                            result[0] =
                                    result(
                                            ProjectDocuments.SaveStatus.CANCELLED,
                                            path,
                                            id,
                                            ProjectDocuments.FileEffect.NONE,
                                            null);
                            return;
                        }
                        if (documents.hasOpen(new DocumentKey("project", Path.of(path)))) {
                            result[0] =
                                    result(
                                            ProjectDocuments.SaveStatus.BUSY,
                                            path,
                                            id,
                                            ProjectDocuments.FileEffect.NONE,
                                            null);
                            return;
                        }
                        files.prepareDestination(path, cancelled);
                        boolean[] restored = {false};
                        try {
                            recovery.publishFileIntent(
                                    ("restore\n" + path).getBytes(StandardCharsets.UTF_8),
                                    () -> {
                                        files.restore(undo.source, cancelled);
                                        restored[0] = true;
                                        undo.used = true;
                                        return true;
                                    });
                            result[0] =
                                    result(
                                            ProjectDocuments.SaveStatus.SAVED,
                                            path,
                                            id,
                                            ProjectDocuments.FileEffect.RESTORED,
                                            null);
                        } catch (IOException | RuntimeException failure) {
                            boolean effect =
                                    restored[0]
                                            || failure
                                                            instanceof
                                                            ProjectSourceFileReader.WriteFailure
                                                                    write
                                                    && write.publication() != null;
                            result[0] =
                                    result(
                                            ProjectDocuments.SaveStatus.UNCERTAIN,
                                            path,
                                            id,
                                            effect
                                                    ? ProjectDocuments.FileEffect.RESTORED
                                                    : ProjectDocuments.FileEffect.NONE,
                                            null);
                        }
                    });
            return result[0] == null
                    ? result(
                            ProjectDocuments.SaveStatus.BUSY,
                            path,
                            id,
                            ProjectDocuments.FileEffect.NONE,
                            null)
                    : result[0];
        } catch (ProjectSourceFileReader.WriteFailure failure) {
            return result(failure.status(), path, id, ProjectDocuments.FileEffect.NONE, null);
        } catch (IOException | RuntimeException failure) {
            return result(
                    ProjectDocuments.SaveStatus.FAILED,
                    path,
                    id,
                    ProjectDocuments.FileEffect.NONE,
                    null);
        }
    }

    private static ProjectDocuments.FileResult result(
            ProjectDocuments.SaveStatus status,
            String path,
            String id,
            ProjectDocuments.FileEffect effect,
            ProjectDocuments.FileUndo undo) {
        return new ProjectDocuments.FileResult(
                status, status.name(), effect, path, id, Optional.ofNullable(undo));
    }
}
