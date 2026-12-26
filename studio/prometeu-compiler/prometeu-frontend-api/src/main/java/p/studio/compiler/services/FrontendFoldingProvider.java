package p.studio.compiler.services;

import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

@FunctionalInterface
public interface FrontendFoldingProvider {
    /**
     * @throws CancellationException if the request was cancelled
     */
    FrontendStructureResult<FrontendFoldingRegion> analyze(
            FrontendStructureDocument document, BooleanSupplier cancelled);
}
