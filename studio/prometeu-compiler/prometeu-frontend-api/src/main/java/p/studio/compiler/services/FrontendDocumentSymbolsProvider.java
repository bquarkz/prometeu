package p.studio.compiler.services;

import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

@FunctionalInterface
public interface FrontendDocumentSymbolsProvider {
    /**
     * @throws CancellationException if the request was cancelled
     */
    FrontendStructureResult<FrontendDocumentSymbol> analyze(
            FrontendStructureDocument document, BooleanSupplier cancelled);
}
