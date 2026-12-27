package p.studio.language.internal;

import java.util.Objects;
import java.util.function.BooleanSupplier;
import p.studio.compiler.services.FrontendDeclarationSnapshot;
import p.studio.compiler.services.FrontendHighlightSnapshot;
import p.studio.compiler.services.FrontendHoverProvider;
import p.studio.language.api.DeclarationSnapshot;
import p.studio.language.api.HoverCandidate;
import p.studio.language.api.HoverLanguage;
import p.studio.language.api.HoverResult;

final class FrontendHoverLanguage implements HoverLanguage {
    private final FrontendHoverProvider provider;

    FrontendHoverLanguage(FrontendHoverProvider provider) {
        this.provider = Objects.requireNonNull(provider);
    }

    @Override
    public HoverResult resolve(DeclarationSnapshot snapshot, BooleanSupplier cancelled) {
        return resolve(snapshot, null, null, cancelled);
    }

    @Override
    public HoverResult resolve(
            DeclarationSnapshot snapshot,
            p.studio.language.api.SignatureHelpDocumentationContext documentation,
            java.util.Locale locale,
            BooleanSupplier cancelled) {
        var sources = snapshot.sources();
        var input =
                new FrontendHighlightSnapshot(
                        FrontendHighlightLanguage.source(sources.document()),
                        sources.sources().stream().map(FrontendHighlightLanguage::source).toList(),
                        sources.contextIdentity());
        var request =
                new FrontendDeclarationSnapshot(
                        input, snapshot.offsetUtf16(), snapshot.contextComplete());
        var result =
                documentation == null
                        ? provider.hover(request, cancelled)
                        : provider.hover(
                                request,
                                FrontendDocumentationInputs.from(documentation),
                                locale,
                                cancelled);
        return new HoverResult(
                result.candidates().stream()
                        .map(c ->
                                new HoverCandidate(
                                        c.displayName(),
                                        c.kind().name(),
                                        c.detail(),
                                        c.origin(),
                                        c.signatures().stream().map(s -> s.label()).toList(),
                                        c.documentation().text(),
                                        c.originalName()))
                        .toList(),
                result.complete(),
                result.available());
    }
}
