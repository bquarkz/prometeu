package p.studio.language.internal;

import java.util.List;
import p.studio.compiler.services.*;
import p.studio.language.api.*;
import p.studio.language.spi.FrontendDiagnosticRunner;

public final class FrontendDiagnostics {
    private FrontendDiagnostics() {}

    public static DiagnosticLanguage language(FrontendDiagnosticProvider provider) {
        return language(provider, (p, input, snapshot, cancelled) -> p.analyze(input, cancelled));
    }

    public static DiagnosticLanguage language(
            FrontendDiagnosticProvider provider, FrontendDiagnosticRunner runner) {
        return (snapshot, cancelled) -> {
            var input =
                    new FrontendDiagnosticSnapshot(
                            source(snapshot.document()),
                            snapshot.sources().stream().map(FrontendDiagnostics::source).toList(),
                            snapshot.contextIdentity(),
                            snapshot.contextComplete());
            var result = runner.analyze(provider, input, snapshot, cancelled);
            return new DiagnosticResult(
                    DiagnosticStatus.valueOf(result.status().name()),
                    result.diagnostics().stream()
                            .map(d ->
                                    new Diagnostic(
                                            d.location()
                                                    .map(l ->
                                                            new DiagnosticLocation(
                                                                    l.path(),
                                                                    l.startOffset(),
                                                                    l.endOffset())),
                                            d.severity(),
                                            d.code(),
                                            d.phase(),
                                            d.messageTemplate(),
                                            d.parameters(),
                                            d.message(),
                                            d.sourcePath(),
                                            d.origin(),
                                            d.identity(),
                                            d.related().stream()
                                                    .map(r ->
                                                            new DiagnosticRelated(
                                                                    r.message(),
                                                                    r.relation(),
                                                                    r.location()
                                                                            .map(l ->
                                                                                    new DiagnosticLocation(
                                                                                            l
                                                                                                    .path(),
                                                                                            l
                                                                                                    .startOffset(),
                                                                                            l
                                                                                                    .endOffset()))))
                                                    .toList()))
                            .toList(),
                    result.completedPhases(),
                    result.limitations());
        };
    }

    private static FrontendSourceDocument source(HighlightSource source) {
        return new FrontendSourceDocument(
                source.path(),
                source.text(),
                source.origin(),
                source.name(),
                source.languageId(),
                source.readOnly(),
                new FrontendEditorialContext(null, null, null),
                List.of(),
                "",
                source.moduleProject(),
                source.modulePath(),
                FrontendSourceRole.valueOf(source.role().name()));
    }
}
