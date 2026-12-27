package p.studio.language.internal;

import java.util.Objects;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import p.studio.compiler.services.*;
import p.studio.language.api.*;

final class FrontendReferenceLanguage implements ReferenceLanguage {
    private final FrontendUsagesProvider provider;

    FrontendReferenceLanguage(FrontendUsagesProvider provider) {
        this.provider = Objects.requireNonNull(provider);
    }

    @Override
    public ReferenceResult search(
            DeclarationSnapshot snapshot,
            Optional<DeclarationTarget> selected,
            BooleanSupplier cancelled) {
        try {
            if (cancelled.getAsBoolean()) return empty(ReferenceStatus.CANCELLED);
            var sources = snapshot.sources();
            var input =
                    new FrontendHighlightSnapshot(
                            FrontendHighlightLanguage.source(sources.document()),
                            sources.sources().stream()
                                    .map(FrontendHighlightLanguage::source)
                                    .toList(),
                            sources.contextIdentity());
            var result =
                    provider.search(
                            new FrontendDeclarationSnapshot(
                                    input, snapshot.offsetUtf16(), snapshot.contextComplete()),
                            selected.map(t ->
                                    new FrontendDeclarationTarget(
                                            t.sourceKey(),
                                            t.startUtf16(),
                                            t.endUtf16(),
                                            t.label(),
                                            FrontendDeclarationTargetKind.valueOf(
                                                    t.kind().name()))),
                            cancelled);
            if (cancelled.getAsBoolean()) return empty(ReferenceStatus.CANCELLED);
            return new ReferenceResult(
                    ReferenceStatus.valueOf(result.status().name()),
                    result.declarations().stream()
                            .map(t ->
                                    new DeclarationTarget(
                                            t.sourceKey(),
                                            t.startUtf16(),
                                            t.endUtf16(),
                                            t.label(),
                                            DeclarationTargetKind.valueOf(t.kind().name())))
                            .toList(),
                    result.usages().stream()
                            .map(t ->
                                    new ReferenceLocation(
                                            t.sourceKey(), t.startUtf16(), t.endUtf16()))
                            .toList(),
                    result.origin()
                            .map(t ->
                                    new ReferenceLocation(
                                            t.sourceKey(), t.startUtf16(), t.endUtf16())));
        } catch (java.util.concurrent.CancellationException ex) {
            return empty(ReferenceStatus.CANCELLED);
        } catch (RuntimeException ex) {
            return empty(ReferenceStatus.FAILED);
        }
    }

    private static ReferenceResult empty(ReferenceStatus status) {
        return new ReferenceResult(status, java.util.List.of(), java.util.List.of());
    }
}
