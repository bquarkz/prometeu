package p.studio.compiler.models;

import p.studio.utilities.structures.ReadOnlyList;

public record IRLifecycleDeclaration(
        ReadOnlyList<IRLifecycleModuleDeclaration> modules,
        IRLifecycleCallableReference projectInit,
        IRLifecycleCallableReference frameRoot,
        ReadOnlyList<IRBackendExecutableFunction.HostCallMetadata> bootstrapCalls) {
    public IRLifecycleDeclaration(
            ReadOnlyList<IRLifecycleModuleDeclaration> modules,
            IRLifecycleCallableReference projectInit,
            IRLifecycleCallableReference frameRoot) {
        this(modules, projectInit, frameRoot, ReadOnlyList.empty());
    }

    public IRLifecycleDeclaration {
        modules = modules == null ? ReadOnlyList.empty() : modules;
        bootstrapCalls = bootstrapCalls == null ? ReadOnlyList.empty() : bootstrapCalls;
    }
}
