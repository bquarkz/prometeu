package p.studio.compiler.models;

import java.util.Objects;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.identifiers.ModuleId;
import p.studio.utilities.structures.ReadOnlyList;

public record IRLifecycleFileDeclaration(
        ModuleId moduleId,
        FileId fileId,
        IRLifecycleCallableReference fileInitFragment,
        IRLifecycleCallableReference projectInit,
        IRLifecycleCallableReference frameRoot,
        ReadOnlyList<IRBackendExecutableFunction.HostCallMetadata> bootstrapCalls) {
    public IRLifecycleFileDeclaration(
            ModuleId moduleId,
            FileId fileId,
            IRLifecycleCallableReference fileInitFragment,
            IRLifecycleCallableReference projectInit,
            IRLifecycleCallableReference frameRoot) {
        this(moduleId, fileId, fileInitFragment, projectInit, frameRoot, ReadOnlyList.empty());
    }

    public IRLifecycleFileDeclaration {
        moduleId = Objects.requireNonNull(moduleId, "moduleId");
        fileId = Objects.requireNonNull(fileId, "fileId");
        bootstrapCalls = bootstrapCalls == null ? ReadOnlyList.empty() : bootstrapCalls;
    }

    public boolean isEmpty() {
        return fileInitFragment == null
                && projectInit == null
                && frameRoot == null
                && bootstrapCalls.isEmpty();
    }
}
