package p.studio.language.api;

import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

@FunctionalInterface
public interface DocumentSymbolsLanguage {
    /**
     * @throws CancellationException if the request was cancelled
     */
    StructureResult<DocumentSymbol> analyze(StructureDocument document, BooleanSupplier cancelled);
}
