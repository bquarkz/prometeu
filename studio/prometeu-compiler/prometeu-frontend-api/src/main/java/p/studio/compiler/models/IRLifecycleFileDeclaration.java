package p.studio.compiler.models;

import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.identifiers.ModuleId;

import java.util.Objects;

public record IRLifecycleFileDeclaration(
        ModuleId moduleId,
        FileId fileId,
        IRLifecycleCallableReference fileInitFragment,
        IRLifecycleCallableReference projectInit,
        IRLifecycleCallableReference frameRoot,
        p.studio.utilities.structures.ReadOnlyList<IRBackendExecutableFunction.HostCallMetadata> bootstrapCalls) {
    public IRLifecycleFileDeclaration(ModuleId moduleId, FileId fileId,
            IRLifecycleCallableReference fileInitFragment, IRLifecycleCallableReference projectInit,
            IRLifecycleCallableReference frameRoot) {
        this(moduleId, fileId, fileInitFragment, projectInit, frameRoot,
                p.studio.utilities.structures.ReadOnlyList.empty());
    }
    public IRLifecycleFileDeclaration {
        moduleId = Objects.requireNonNull(moduleId, "moduleId");
        fileId = Objects.requireNonNull(fileId, "fileId");
        bootstrapCalls = bootstrapCalls == null ? p.studio.utilities.structures.ReadOnlyList.empty() : bootstrapCalls;
    }

    public boolean isEmpty() {
        return fileInitFragment == null && projectInit == null && frameRoot == null && bootstrapCalls.isEmpty();
    }
}
