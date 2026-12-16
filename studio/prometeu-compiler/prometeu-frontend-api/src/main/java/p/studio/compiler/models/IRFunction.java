package p.studio.compiler.models;

import p.studio.compiler.source.Span;
import p.studio.compiler.source.identifiers.FileId;

public record IRFunction(
        FileId fileId,
        String name,
        int parameterCount,
        boolean hasExplicitReturnType,
        Span span) {
}
