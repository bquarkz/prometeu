package p.studio.core.runtime;

import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.project.ProjectReference;
import p.studio.api.runtime.RuntimeLogEntry;

import java.util.function.Consumer;

public interface RuntimeGateway {
    record InstalledSourceIdentity(java.nio.file.Path path, String revision) { }
    default java.util.Optional<InstalledSourceIdentity> resolveInstalledSource(ProjectReference project,
            p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef reference,
            java.util.function.BooleanSupplier cancelled) { return java.util.Optional.empty(); }
    RuntimeConnection start(ProjectReference project, ProjectLocalStudioSetup setup,
            Consumer<RuntimeLogEntry> logs) throws Exception;

    default RuntimeConnection startCartridge(java.nio.file.Path cartridge, ProjectReference project, ProjectLocalStudioSetup setup,
            Consumer<RuntimeLogEntry> logs, p.studio.api.execution.PlayOptions options, String runId,
            p.studio.api.execution.ExecutionSources sources, Consumer<p.studio.api.execution.RuntimeDiagnostic> diagnostics) throws Exception {
        return start(project, setup, logs, options, runId, sources, diagnostics);
    }

    default boolean interactive() {return false;}
    default RuntimeConnection start(ProjectReference project, ProjectLocalStudioSetup setup,
            Consumer<RuntimeLogEntry> logs, p.studio.api.execution.PlayOptions options, String runId,
            p.studio.api.execution.ExecutionSources sources, Consumer<p.studio.api.execution.RuntimeDiagnostic> diagnostics) throws Exception {
        return start(project, setup, logs, options);
    }
    default RuntimeConnection start(ProjectReference project, ProjectLocalStudioSetup setup,
            Consumer<RuntimeLogEntry> logs,p.studio.api.execution.PlayOptions options) throws Exception {
        if(options.disposableSave())throw new UnsupportedOperationException("Disposable Play unavailable");
        return start(project,setup,logs);
    }
}
