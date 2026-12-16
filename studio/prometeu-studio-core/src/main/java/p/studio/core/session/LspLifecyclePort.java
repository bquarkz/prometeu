package p.studio.core.session;

import p.studio.api.project.ProjectReference;
import p.studio.api.session.ProjectDocuments;

import java.util.List;
import java.util.function.Supplier;

public interface LspLifecyclePort {
    void boot(ProjectReference project);

    void shutdown(ProjectReference project);

    default void bindEditorDocuments(ProjectReference project, Supplier<List<ProjectDocuments.Document>> documents) {}

    default p.studio.api.automation.DocumentHandoff documents(ProjectReference project,
            java.util.function.Supplier<p.studio.api.automation.ManualLease> editing) {
        return new p.studio.api.automation.DocumentHandoff() {
            public java.util.concurrent.CompletionStage<Boolean> hasUnsavedChanges() { return java.util.concurrent.CompletableFuture.completedFuture(false); }
            public java.util.concurrent.CompletionStage<Void> saveAll() { return java.util.concurrent.CompletableFuture.completedFuture(null); }
            public java.util.concurrent.CompletionStage<Void> refreshFromDisk() { return java.util.concurrent.CompletableFuture.completedFuture(null); }
        };
    }
    default p.studio.api.session.ProjectLanguageService language(ProjectReference project) {
        return p.studio.api.session.ProjectLanguageService.unavailable();
    }
}
