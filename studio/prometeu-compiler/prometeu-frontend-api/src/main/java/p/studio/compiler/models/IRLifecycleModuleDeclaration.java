package p.studio.compiler.models;

import p.studio.compiler.source.identifiers.ModuleId;
import p.studio.utilities.structures.ReadOnlyList;

import java.util.Objects;

public record IRLifecycleModuleDeclaration(
        ModuleId moduleId,
        ReadOnlyList<IRLifecycleCallableReference> fileInitFragments) {
    public IRLifecycleModuleDeclaration {
        moduleId = Objects.requireNonNull(moduleId, "moduleId");
        fileInitFragments = fileInitFragments == null ? ReadOnlyList.empty() : fileInitFragments;
    }
}
