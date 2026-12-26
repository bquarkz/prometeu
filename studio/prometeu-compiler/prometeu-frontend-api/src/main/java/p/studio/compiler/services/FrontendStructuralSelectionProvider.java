package p.studio.compiler.services;

import java.util.function.BooleanSupplier;

@FunctionalInterface
public interface FrontendStructuralSelectionProvider {
    /** Returns strict expansions of the given byte selection, from innermost to outermost. */
    FrontendStructureResult<FrontendStructuralSelectionRange> analyze(
            FrontendStructureDocument document,
            int anchorOffset,
            int caretOffset,
            BooleanSupplier cancelled);
}
