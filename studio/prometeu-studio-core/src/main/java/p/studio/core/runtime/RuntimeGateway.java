package p.studio.core.runtime;

import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import p.studio.api.execution.ExecutionSources;
import p.studio.api.execution.PlayOptions;
import p.studio.api.execution.RuntimeDiagnostic;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;
import p.studio.api.project.ProjectReference;
import p.studio.api.runtime.RuntimeLogEntry;

public interface RuntimeGateway {
    record InstalledSourceIdentity(Path path, String revision) {}

    default Optional<InstalledSourceIdentity> resolveInstalledSource(
            ProjectReference project, CodeDocumentRef reference, BooleanSupplier cancelled) {
        return Optional.empty();
    }

    default AutoCloseable observeInstalledSources(
            ProjectReference project, Set<CodeDocumentRef> references, Runnable changed) {
        return () -> {};
    }

    RuntimeConnection start(
            ProjectReference project, ProjectLocalStudioSetup setup, Consumer<RuntimeLogEntry> logs)
            throws Exception;

    default RuntimeConnection startCartridge(
            Path cartridge,
            ProjectReference project,
            ProjectLocalStudioSetup setup,
            Consumer<RuntimeLogEntry> logs,
            PlayOptions options,
            String runId,
            ExecutionSources sources,
            Consumer<RuntimeDiagnostic> diagnostics)
            throws Exception {
        return start(project, setup, logs, options, runId, sources, diagnostics);
    }

    default boolean interactive() {
        return false;
    }

    default RuntimeConnection start(
            ProjectReference project,
            ProjectLocalStudioSetup setup,
            Consumer<RuntimeLogEntry> logs,
            PlayOptions options,
            String runId,
            ExecutionSources sources,
            Consumer<RuntimeDiagnostic> diagnostics)
            throws Exception {
        return start(project, setup, logs, options);
    }

    default RuntimeConnection start(
            ProjectReference project,
            ProjectLocalStudioSetup setup,
            Consumer<RuntimeLogEntry> logs,
            PlayOptions options)
            throws Exception {
        if (options.disposableSave())
            throw new UnsupportedOperationException("Disposable Play unavailable");
        return start(project, setup, logs);
    }
}
