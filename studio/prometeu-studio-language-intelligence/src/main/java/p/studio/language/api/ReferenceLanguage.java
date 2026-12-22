package p.studio.language.api;

import java.util.Optional;
import java.util.function.BooleanSupplier;

public interface ReferenceLanguage {
    ReferenceResult search(
            DeclarationSnapshot snapshot,
            Optional<DeclarationTarget> selected,
            BooleanSupplier cancelled);
}
