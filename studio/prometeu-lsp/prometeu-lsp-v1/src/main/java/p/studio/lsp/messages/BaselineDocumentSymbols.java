package p.studio.lsp.messages;

import java.util.List;

public record BaselineDocumentSymbols(
        List<BaselineDocumentSymbol> symbols) {

    public BaselineDocumentSymbols {
        symbols = symbols == null ? List.of() : List.copyOf(symbols);
    }

    public static BaselineDocumentSymbols empty() {
        return new BaselineDocumentSymbols(List.of());
    }
}
