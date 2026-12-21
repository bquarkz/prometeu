package p.studio.compiler.services;

import java.util.function.BooleanSupplier;

public interface FrontendDeclarationProvider {
    FrontendDeclarationResult resolve(
            FrontendDeclarationSnapshot snapshot, BooleanSupplier cancelled);
}
