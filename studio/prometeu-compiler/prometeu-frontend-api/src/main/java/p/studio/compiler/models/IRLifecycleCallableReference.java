package p.studio.compiler.models;

import java.util.Objects;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.identifiers.CallableId;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.identifiers.ModuleId;

public record IRLifecycleCallableReference(
        ModuleId moduleId,
        FileId fileId,
        CallableId callableId,
        IRLifecycleCallableRole role,
        Span origin) {
    public IRLifecycleCallableReference {
        moduleId = Objects.requireNonNull(moduleId, "moduleId");
        fileId = Objects.requireNonNull(fileId, "fileId");
        callableId = Objects.requireNonNull(callableId, "callableId");
        role = Objects.requireNonNull(role, "role");
        origin = origin == null ? Span.none() : origin;
    }
}
