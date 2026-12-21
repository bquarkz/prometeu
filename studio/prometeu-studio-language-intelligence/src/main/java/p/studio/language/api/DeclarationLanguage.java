package p.studio.language.api;

import java.util.function.BooleanSupplier;

public interface DeclarationLanguage {
    DeclarationResult resolve(DeclarationSnapshot snapshot, BooleanSupplier cancelled);
}
