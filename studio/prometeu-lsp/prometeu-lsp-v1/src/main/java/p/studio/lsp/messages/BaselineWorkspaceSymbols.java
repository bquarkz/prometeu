package p.studio.lsp.messages;

import java.util.List;

public record BaselineWorkspaceSymbols(
        List<BaselineWorkspaceSymbol> symbols) {

    public BaselineWorkspaceSymbols {
        symbols = symbols == null ? List.of() : List.copyOf(symbols);
    }

    public static BaselineWorkspaceSymbols empty() {
        return new BaselineWorkspaceSymbols(List.of());
    }
}
