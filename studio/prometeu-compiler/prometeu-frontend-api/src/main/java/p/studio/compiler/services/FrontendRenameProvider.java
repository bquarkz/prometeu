package p.studio.compiler.services;

import java.util.function.BooleanSupplier;

/**
 * Produces binding-checked proposals. Consumers must also verify complete project diagnostics
 * before and after the proposed changes before allowing publication.
 */
public interface FrontendRenameProvider {
    FrontendRenameIdentification identify(
            FrontendDeclarationSnapshot snapshot, BooleanSupplier cancelled);

    FrontendRenameAnalysis analyze(
            FrontendDeclarationSnapshot snapshot,
            FrontendDeclarationTarget selected,
            String newName,
            BooleanSupplier cancelled);
}
