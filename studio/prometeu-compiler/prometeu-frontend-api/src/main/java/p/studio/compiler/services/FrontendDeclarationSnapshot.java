package p.studio.compiler.services;

public record FrontendDeclarationSnapshot(
        FrontendHighlightSnapshot sources, int offsetUtf16, boolean contextComplete) {}
