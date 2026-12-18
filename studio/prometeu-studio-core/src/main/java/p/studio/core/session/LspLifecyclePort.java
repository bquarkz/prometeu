package p.studio.core.session;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;
import p.studio.api.automation.DocumentHandoff;
import p.studio.api.automation.ManualLease;
import p.studio.api.project.ProjectReference;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ProjectLanguageService;

public interface LspLifecyclePort {
    void boot(ProjectReference project);

    void shutdown(ProjectReference project);

    default void bindEditorDocuments(
            ProjectReference project, Supplier<List<ProjectDocuments.Document>> documents) {}

    default DocumentHandoff documents(ProjectReference project, Supplier<ManualLease> editing) {
        return new DocumentHandoff() {
            public CompletionStage<Boolean> hasUnsavedChanges() {
                return CompletableFuture.completedFuture(false);
            }

            public CompletionStage<Void> saveAll() {
                return CompletableFuture.completedFuture(null);
            }

            public CompletionStage<Void> refreshFromDisk() {
                return CompletableFuture.completedFuture(null);
            }
        };
    }

    default ProjectLanguageService language(ProjectReference project) {
        return ProjectLanguageService.unavailable();
    }
}
