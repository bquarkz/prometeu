package p.studio.compiler.services;

import java.util.Optional;
import java.util.function.BooleanSupplier;

public interface FrontendUsagesProvider {
    FrontendUsagesResult search(
            FrontendDeclarationSnapshot snapshot,
            Optional<FrontendDeclarationTarget> selected,
            BooleanSupplier cancelled);
}
