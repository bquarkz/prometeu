package p.studio.language.internal;

import java.util.Objects;
import java.util.function.BooleanSupplier;
import p.studio.compiler.services.FrontendDeclarationProvider;
import p.studio.compiler.services.FrontendDeclarationSnapshot;
import p.studio.compiler.services.FrontendHighlightSnapshot;
import p.studio.language.api.DeclarationLanguage;
import p.studio.language.api.DeclarationResult;
import p.studio.language.api.DeclarationSnapshot;
import p.studio.language.api.DeclarationStatus;
import p.studio.language.api.DeclarationTarget;
import p.studio.language.api.DeclarationTargetKind;

final class FrontendDeclarationLanguage implements DeclarationLanguage {
    private final FrontendDeclarationProvider provider;

    FrontendDeclarationLanguage(FrontendDeclarationProvider provider) {
        this.provider = Objects.requireNonNull(provider);
    }

    @Override
    public DeclarationResult resolve(DeclarationSnapshot snapshot, BooleanSupplier cancelled) {
        var sources = snapshot.sources();
        var input =
                new FrontendHighlightSnapshot(
                        FrontendHighlightLanguage.source(sources.document()),
                        sources.sources().stream().map(FrontendHighlightLanguage::source).toList(),
                        sources.contextIdentity());
        var result =
                provider.resolve(
                        new FrontendDeclarationSnapshot(
                                input, snapshot.offsetUtf16(), snapshot.contextComplete()),
                        cancelled);
        return new DeclarationResult(
                DeclarationStatus.valueOf(result.status().name()),
                result.targets().stream()
                        .map(t ->
                                new DeclarationTarget(
                                        t.sourceKey(),
                                        t.startUtf16(),
                                        t.endUtf16(),
                                        t.label(),
                                        DeclarationTargetKind.valueOf(t.kind().name())))
                        .toList());
    }
}
