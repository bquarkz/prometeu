package p.studio.language.api;

import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

@FunctionalInterface
public interface FoldingLanguage {
    /**
     * @throws CancellationException if the request was cancelled
     */
    StructureResult<FoldingRegion> analyze(StructureDocument document, BooleanSupplier cancelled);
}
