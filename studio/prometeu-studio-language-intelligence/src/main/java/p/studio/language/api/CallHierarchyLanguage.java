package p.studio.language.api;

import java.util.function.BooleanSupplier;

@FunctionalInterface
public interface CallHierarchyLanguage {
    CallHierarchyResult resolve(DeclarationSnapshot snapshot, BooleanSupplier cancelled);
}
