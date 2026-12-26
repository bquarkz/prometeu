package p.studio.language.api;

import java.util.function.BooleanSupplier;

@FunctionalInterface
public interface StructuralSelectionLanguage {
    /** Returns strict expansions of the given selection, from innermost to outermost. */
    StructureResult<StructuralSelectionRange> analyze(
            StructureDocument document, int anchorUtf16, int caretUtf16, BooleanSupplier cancelled);
}
