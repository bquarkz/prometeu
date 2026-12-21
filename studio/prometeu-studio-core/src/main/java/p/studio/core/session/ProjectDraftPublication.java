package p.studio.core.session;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.ProjectDocumentRecovery;
import p.studio.api.session.ProjectDocuments;
import p.studio.core.project.ProjectSourceFileReader;
import p.studio.document.api.DocumentKey;
import p.studio.document.api.SaveResult;
import p.studio.document.impl.DefaultDocumentSession;
import p.studio.document.impl.TransactionalRecoveryStore;

/** First publication requires a matching durable tab and a guarded identity transition. */
final class ProjectDraftPublication {
    private final DefaultDocumentSession documents;
    private final TransactionalRecoveryStore recovery;
    private final ProjectSourceFileReader files;
    private final String language;

    ProjectDraftPublication(
            DefaultDocumentSession documents,
            TransactionalRecoveryStore recovery,
            ProjectSourceFileReader files,
            String language) {
        this.documents = documents;
        this.recovery = recovery;
        this.files = files;
        this.language = language;
    }

    ProjectDocuments.SaveResult save(
            ProjectDocumentBinding binding,
            int revision,
            String path,
            boolean approveConversion,
            BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) return result(ProjectDocuments.SaveStatus.CANCELLED);
        var document = binding.textDocument();
        if (document.snapshot().revision() != revision)
            return result(ProjectDocuments.SaveStatus.STALE);
        try {
            var id = files.newSourceId(path);
            var destination = new DocumentKey("project", Path.of(path));
            // Validate the layout before causing an irreversible filesystem effect.
            var before = binding.snapshot();
            var unbound = !before.bound();
            var initial = recovery.snapshot();
            updatedLayout(initial.layout(), before.id(), path, unbound, before.revision());
            if (cancelled.getAsBoolean()) return result(ProjectDocuments.SaveStatus.CANCELLED);
            var publication =
                    unbound
                            ? documents.publishDraft(document, destination, revision)
                            : documents.publishBoundCopy(
                                    document, destination, revision, approveConversion);
            if (publication != SaveResult.UNCERTAIN)
                return result(
                        publication == SaveResult.CONFLICT
                                ? ProjectDocuments.SaveStatus.CONFLICT
                                : ProjectDocuments.SaveStatus.FAILED);
            if (documents.reconcileBindingCopy(document, destination) != SaveResult.SAVED)
                return result(ProjectDocuments.SaveStatus.UNCERTAIN);
            var read = files.read(path, language, () -> false);
            if (!(read instanceof ProjectSourceReader.Snapshot source) || !id.equals(source.id()))
                return result(ProjectDocuments.SaveStatus.UNCERTAIN);
            var current = recovery.snapshot();
            var latest = binding.snapshot();
            var layout =
                    updatedLayout(current.layout(), latest.id(), path, unbound, latest.revision());
            boolean bound =
                    unbound
                            ? documents.bindPublishedDraft(
                                    document,
                                    destination,
                                    latest.revision(),
                                    current.revision(),
                                    layout)
                            : documents.bindPublishedCopy(
                                    document,
                                    destination,
                                    latest.revision(),
                                    current.revision(),
                                    layout);
            if (!bound) return result(ProjectDocuments.SaveStatus.UNCERTAIN);
            binding.bindSource(source);
            var state = binding.snapshot();
            return new ProjectDocuments.SaveResult(
                    ProjectDocuments.SaveStatus.SAVED,
                    "",
                    Optional.of(
                            new ProjectDocuments.Receipt(
                                    state.id(),
                                    state.path(),
                                    state.binding(),
                                    revision,
                                    source.format().sha256())),
                    Optional.of(source));
        } catch (IOException | RuntimeException failure) {
            return result(
                    document.snapshot().uncertain()
                            ? ProjectDocuments.SaveStatus.UNCERTAIN
                            : ProjectDocuments.SaveStatus.FAILED);
        }
    }

    private static byte[] updatedLayout(
            byte[] bytes, String id, String path, boolean unbound, int revision)
            throws IOException {
        var layout = RecoveryLayoutCodec.decodeLayout(bytes);
        var tabs = new ArrayList<ProjectDocumentRecovery.Tab>();
        boolean found = false;
        for (var tab : layout.tabs()) {
            if (!tab.id().equals(id)) {
                tabs.add(tab);
                continue;
            }
            if (found || (tab.source() == null) != unbound)
                throw new IOException("Document layout is stale");
            found = true;
            tabs.add(
                    new ProjectDocumentRecovery.Tab(
                            tab.id(),
                            new CodeDocumentRef(CodeDocumentRef.Kind.FILE, path),
                            revision,
                            tab.pinned(),
                            tab.caret(),
                            tab.anchor(),
                            tab.scrollX(),
                            tab.scrollY()));
        }
        if (!found) throw new IOException("Draft tab is not durable");
        return RecoveryLayoutCodec.encodeLayout(
                new ProjectDocumentRecovery.Layout(tabs, layout.activeId()));
    }

    private static ProjectDocuments.SaveResult result(ProjectDocuments.SaveStatus status) {
        return new ProjectDocuments.SaveResult(status, status.name());
    }
}
