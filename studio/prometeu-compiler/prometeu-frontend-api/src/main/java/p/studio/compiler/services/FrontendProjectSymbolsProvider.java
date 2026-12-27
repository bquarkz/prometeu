package p.studio.compiler.services;

import java.util.List;
import java.util.function.BooleanSupplier;

/** Searches captured sources. The resulting workspace symbol offsets are UTF-8 bytes. */
@FunctionalInterface
public interface FrontendProjectSymbolsProvider {
    FrontendStructureResult<FrontendWorkspaceSymbol> search(
            List<FrontendSourceDocument> sources, String query, BooleanSupplier cancelled);
}
