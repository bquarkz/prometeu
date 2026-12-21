package p.studio.compiler.services;

import java.nio.file.Path;

public record FrontendDeclarationTarget(
        Path sourceKey,
        int startUtf16,
        int endUtf16,
        String label,
        FrontendDeclarationTargetKind kind) {}
