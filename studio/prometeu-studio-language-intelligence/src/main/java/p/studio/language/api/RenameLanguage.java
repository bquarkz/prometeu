package p.studio.language.api;

import java.util.function.BooleanSupplier;

public interface RenameLanguage {
    RenameIdentification identify(RenameSnapshot snapshot, BooleanSupplier cancelled);

    RenameAnalysis analyze(
            RenameSnapshot snapshot,
            DeclarationTarget selected,
            String newName,
            BooleanSupplier cancelled);
}
