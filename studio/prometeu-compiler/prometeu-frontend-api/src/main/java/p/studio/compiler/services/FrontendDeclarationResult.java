package p.studio.compiler.services;

import java.util.List;

public record FrontendDeclarationResult(
        FrontendDeclarationStatus status, List<FrontendDeclarationTarget> targets) {
    public FrontendDeclarationResult {
        targets = List.copyOf(targets);
    }
}
