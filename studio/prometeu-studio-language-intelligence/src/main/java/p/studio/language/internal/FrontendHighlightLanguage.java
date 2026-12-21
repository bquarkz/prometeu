package p.studio.language.internal;

import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import p.studio.compiler.services.FrontendEditorialContext;
import p.studio.compiler.services.FrontendHighlightProvider;
import p.studio.compiler.services.FrontendHighlightSnapshot;
import p.studio.compiler.services.FrontendSourceDocument;
import p.studio.compiler.services.FrontendSourceRole;
import p.studio.language.api.HighlightLanguage;
import p.studio.language.api.HighlightResult;
import p.studio.language.api.HighlightSnapshot;
import p.studio.language.api.HighlightSource;
import p.studio.language.api.HighlightSpan;

final class FrontendHighlightLanguage implements HighlightLanguage {
    private final FrontendHighlightProvider provider;

    FrontendHighlightLanguage(FrontendHighlightProvider provider) {
        this.provider = Objects.requireNonNull(provider);
    }

    @Override
    public HighlightResult analyze(HighlightSnapshot snapshot, BooleanSupplier cancelled) {
        var input =
                new FrontendHighlightSnapshot(
                        source(snapshot.document()),
                        snapshot.sources().stream().map(FrontendHighlightLanguage::source).toList(),
                        snapshot.contextIdentity());
        var result = Objects.requireNonNull(provider.analyze(input, cancelled));
        if (!input.equals(result.snapshot()))
            throw new IllegalStateException("Highlight snapshot mismatch");
        return new HighlightResult(
                snapshot,
                result.spans().stream()
                        .map(span ->
                                new HighlightSpan(span.startUtf16(), span.endUtf16(), span.kind()))
                        .toList());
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
