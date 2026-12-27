package p.studio.compiler;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import p.studio.compiler.services.FrontendDocumentSymbol;
import p.studio.compiler.services.FrontendProjectSymbolsProvider;
import p.studio.compiler.services.FrontendSourceDocument;
import p.studio.compiler.services.FrontendSourceRole;
import p.studio.compiler.services.FrontendStructureDocument;
import p.studio.compiler.services.FrontendStructureResult;
import p.studio.compiler.services.FrontendStructureStatus;
import p.studio.compiler.services.FrontendWorkspaceSymbol;

final class PbsFrontendProjectSymbolsProvider implements FrontendProjectSymbolsProvider {
    @Override
    public FrontendStructureResult<FrontendWorkspaceSymbol> search(
            List<FrontendSourceDocument> sources, String query, BooleanSupplier cancelled) {
        Runnable check =
                () -> {
                    if (cancelled.getAsBoolean()) throw new CancellationException();
                };
        var occurrences = new HashMap<Path, Integer>();
        for (var source : sources) {
            check.run();
            occurrences.merge(source.path(), 1, Integer::sum);
        }
        var results = new ArrayList<FrontendWorkspaceSymbol>();
        String pattern = query.strip().toLowerCase(Locale.ROOT);
        boolean partial = false;
        for (var source : sources) {
            check.run();
            if (!source.languageId().equals("pbs")) continue;
            if (occurrences.get(source.path()) != 1
                    || PbsFrontendStructure.hasUnpairedSurrogate(source.text(), check)) {
                partial = true;
                continue;
            }
            var analysis =
                    PbsFrontendStructure.symbols(
                            new FrontendStructureDocument(
                                    source.path(),
                                    source.text(),
                                    source.origin(),
                                    source.sourceRole() == FrontendSourceRole.MODULE_SURFACE),
                            cancelled);
            partial |= analysis.status() != FrontendStructureStatus.COMPLETE;
            collect(analysis.items(), "", pattern, source.path(), results, check);
        }
        check.run();
        results.sort(
                Comparator.comparingInt((FrontendWorkspaceSymbol hit) -> rank(hit.name(), pattern))
                        .thenComparing(FrontendWorkspaceSymbol::name, String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(
                                FrontendWorkspaceSymbol::containerName,
                                String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(FrontendWorkspaceSymbol::path)
                        .thenComparingInt(FrontendWorkspaceSymbol::startOffset));
        check.run();
        return new FrontendStructureResult<>(
                partial ? FrontendStructureStatus.PARTIAL : FrontendStructureStatus.COMPLETE,
                results);
    }

    private static void collect(
            List<FrontendDocumentSymbol> symbols,
            String container,
            String query,
            Path path,
            List<FrontendWorkspaceSymbol> results,
            Runnable check) {
        for (var symbol : symbols) {
            check.run();
            String qualified =
                    container.isEmpty() ? symbol.name() : container + "." + symbol.name();
            if ((symbol.name().toLowerCase(Locale.ROOT).contains(query)
                            || query.indexOf('.') >= 0
                                    && qualified.toLowerCase(Locale.ROOT).contains(query))
                    && symbol.selectionEnd() > symbol.selectionStart())
                results.add(
                        new FrontendWorkspaceSymbol(
                                symbol.name(),
                                symbol.kind(),
                                symbol.detail(),
                                container,
                                path,
                                symbol.selectionStart(),
                                symbol.selectionEnd(),
                                symbol.presentation()));
            collect(symbol.children(), qualified, query, path, results, check);
        }
    }

    private static int rank(String name, String query) {
        String normalized = name.toLowerCase(Locale.ROOT);
        if (normalized.equals(query)) return 0;
        return normalized.startsWith(query) ? 1 : 2;
    }
}
