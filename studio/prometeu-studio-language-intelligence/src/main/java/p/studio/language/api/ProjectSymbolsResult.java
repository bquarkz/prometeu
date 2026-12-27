package p.studio.language.api;

import java.util.List;
import java.util.Objects;

public record ProjectSymbolsResult(DeclarationStatus status, List<ProjectSymbol> symbols) {
    public ProjectSymbolsResult {
        Objects.requireNonNull(status);
        symbols = List.copyOf(symbols);
    }
}
