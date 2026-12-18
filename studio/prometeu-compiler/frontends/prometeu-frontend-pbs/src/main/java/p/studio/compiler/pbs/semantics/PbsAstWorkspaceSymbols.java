package p.studio.compiler.pbs.semantics;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import p.studio.compiler.pbs.ast.PbsAst;

final class PbsAstWorkspaceSymbols {
    private PbsAstWorkspaceSymbols() {}

    static List<PbsEditorialWorkspaceSymbol> list(final PbsAst.File ast, final String query) {
        if (ast == null) {
            return List.of();
        }
        final ArrayList<PbsEditorialWorkspaceSymbol> symbols = new ArrayList<>();
        for (final PbsEditorialDocumentSymbol topDecl : PbsAstDocumentSymbols.list(ast)) {
            flatten(topDecl, "", query, symbols);
        }
        return List.copyOf(symbols);
    }

    private static void flatten(
            final PbsEditorialDocumentSymbol symbol,
            final String containerName,
            final String query,
            final ArrayList<PbsEditorialWorkspaceSymbol> symbols) {
        if (matches(symbol.name(), query)) {
            symbols.add(
                    new PbsEditorialWorkspaceSymbol(
                            symbol.name(),
                            symbol.kind(),
                            symbol.detail(),
                            containerName,
                            symbol.span()));
        }
        for (final PbsEditorialDocumentSymbol child : symbol.children()) {
            flatten(child, symbol.name(), query, symbols);
        }
    }

    static boolean matches(final String name, final String query) {
        if (name == null || name.isBlank()) {
            return false;
        }
        if (query == null || query.isBlank()) {
            return true;
        }
        return name.toLowerCase(Locale.ROOT).contains(query.trim().toLowerCase(Locale.ROOT));
    }
}
