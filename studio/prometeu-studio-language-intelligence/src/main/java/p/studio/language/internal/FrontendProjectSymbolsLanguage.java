package p.studio.language.internal;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import p.studio.compiler.services.FrontendProjectSymbolsProvider;
import p.studio.language.api.DeclarationStatus;
import p.studio.language.api.DeclarationTarget;
import p.studio.language.api.DeclarationTargetKind;
import p.studio.language.api.HighlightSource;
import p.studio.language.api.ProjectSymbol;
import p.studio.language.api.ProjectSymbolsLanguage;
import p.studio.language.api.ProjectSymbolsResult;

record FrontendProjectSymbolsLanguage(FrontendProjectSymbolsProvider provider)
        implements ProjectSymbolsLanguage {
    @Override
    public ProjectSymbolsResult resolve(
            List<HighlightSource> sources,
            String query,
            boolean contextComplete,
            BooleanSupplier cancelled) {
        var input = new ArrayList<p.studio.compiler.services.FrontendSourceDocument>();
        var searchable = new HashMap<Path, String>();
        var ambiguous = new HashSet<Path>();
        for (var source : sources) {
            check(cancelled);
            input.add(FrontendHighlightLanguage.source(source));
            if (searchable.putIfAbsent(source.path(), source.text()) != null)
                ambiguous.add(source.path());
        }
        var result = provider.search(List.copyOf(input), query, cancelled);
        check(cancelled);
        var status =
                switch (result.status()) {
                    case COMPLETE ->
                            contextComplete ? DeclarationStatus.FOUND : DeclarationStatus.PARTIAL;
                    case PARTIAL -> DeclarationStatus.PARTIAL;
                    case UNAVAILABLE -> DeclarationStatus.UNAVAILABLE;
                    case FAILED -> DeclarationStatus.FAILED;
                };
        if (status == DeclarationStatus.UNAVAILABLE || status == DeclarationStatus.FAILED)
            return new ProjectSymbolsResult(status, List.of());
        var offsets = new HashMap<Path, FrontendStructureLanguages.Offsets>();
        var symbols = new ArrayList<ProjectSymbol>();
        for (var item : result.items()) {
            check(cancelled);
            String source = searchable.get(item.path());
            if (source == null || ambiguous.contains(item.path())) {
                status = DeclarationStatus.PARTIAL;
                continue;
            }
            var mapping =
                    offsets.computeIfAbsent(
                            item.path(),
                            ignored -> new FrontendStructureLanguages.Offsets(source, cancelled));
            int start = mapping.at(item.startOffset());
            int end = mapping.at(item.endOffset());
            if (start < 0 || end <= start) {
                status = DeclarationStatus.PARTIAL;
                continue;
            }
            symbols.add(
                    new ProjectSymbol(
                            item.name(),
                            item.kind().name(),
                            item.detail(),
                            item.containerName(),
                            new DeclarationTarget(
                                    item.path(),
                                    start,
                                    end,
                                    item.name(),
                                    DeclarationTargetKind.DECLARATION),
                            FrontendStructureLanguages.presentation(item.presentation())));
        }
        return new ProjectSymbolsResult(
                symbols.isEmpty() && status == DeclarationStatus.FOUND
                        ? DeclarationStatus.NO_RESULT
                        : status,
                symbols);
    }

    private static void check(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) throw new CancellationException();
    }
}
