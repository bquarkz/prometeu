package p.studio.language.internal;

import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import p.studio.compiler.services.FrontendDeclarationSnapshot;
import p.studio.compiler.services.FrontendHighlightSnapshot;
import p.studio.compiler.services.FrontendSignatureHelpProvider;
import p.studio.language.api.DeclarationSnapshot;
import p.studio.language.api.SignatureHelpCandidate;
import p.studio.language.api.SignatureHelpLanguage;
import p.studio.language.api.SignatureHelpReason;
import p.studio.language.api.SignatureHelpResult;

final class FrontendSignatureHelpLanguage implements SignatureHelpLanguage {
    private final FrontendSignatureHelpProvider provider;

    FrontendSignatureHelpLanguage(FrontendSignatureHelpProvider provider) {
        this.provider = Objects.requireNonNull(provider);
    }

    @Override
    public Set<String> triggerCharacters() {
        return Set.copyOf(provider.triggerCharacters());
    }

    @Override
    public Set<String> retriggerCharacters() {
        return Set.copyOf(provider.retriggerCharacters());
    }

    @Override
    public SignatureHelpResult resolve(
            DeclarationSnapshot snapshot, SignatureHelpReason reason, BooleanSupplier cancelled) {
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
                        p.studio.compiler.services.FrontendSignatureHelpReason.valueOf(
                                reason.name()),
                        cancelled);
        return fromFrontend(result);
    }

    private static SignatureHelpResult fromFrontend(
            p.studio.compiler.services.FrontendSignatureHelpResult result) {
        return new SignatureHelpResult(
                result.signatures().stream()
                        .map(s ->
                                new SignatureHelpCandidate(
                                        s.label(),
                                        s.parameterLabels(),
                                        s.documentation(),
                                        s.resource()
                                                .map(r ->
                                                        new p.studio.language.api
                                                                .SignatureHelpDocumentationResource(
                                                                r.sourcePath(),
                                                                r.moduleProject(),
                                                                r.modulePath(),
                                                                r.key())),
                                        p.studio.language.api.SignatureHelpCompatibility.valueOf(
                                                s.compatibility().name())))
                        .toList(),
                result.activeSignature(),
                result.activeParameter(),
                result.complete(),
                result.available(),
                result.callRange()
                        .map(range ->
                                new p.studio.language.api.SignatureHelpRange(
                                        range.startUtf16(), range.endUtf16())));
    }

    @Override
    public SignatureHelpResult resolveDocumentation(
            SignatureHelpResult result,
            p.studio.language.api.SignatureHelpDocumentationContext context,
            java.util.Locale locale,
            BooleanSupplier cancelled) {
        var candidates =
                result.candidates().stream()
                        .map(c ->
                                new p.studio.compiler.services.FrontendSignature(
                                        c.label(),
                                        c.parameters(),
                                        c.documentation(),
                                        c.resource()
                                                .map(r ->
                                                        new p.studio.compiler.services
                                                                .FrontendDocumentationResource(
                                                                r.sourcePath(),
                                                                r.moduleProject(),
                                                                r.modulePath(),
                                                                r.key())),
                                        p.studio.compiler.services.FrontendSignatureCompatibility
                                                .valueOf(c.compatibility().name())))
                        .toList();
        var input =
                new p.studio.compiler.services.FrontendSignatureHelpResult(
                        candidates,
                        result.activeSignature(),
                        result.activeParameter(),
                        result.complete(),
                        result.available(),
                        result.callRange()
                                .map(r ->
                                        new p.studio.compiler.services.FrontendSignatureHelpRange(
                                                r.startUtf16(), r.endUtf16())));
        var project = context.project();
        var resources =
                new p.studio.compiler.services.FrontendDocumentationContext() {
                    public java.nio.file.Path projectRoot() {
                        return project.map(p -> p.projectRoot()).orElse(null);
                    }

                    public java.util.Set<java.nio.file.Path> files() {
                        return project.map(p -> p.files()).orElse(java.util.Set.of());
                    }

                    public java.util.Set<java.nio.file.Path> symbolicLinks() {
                        return project.map(p -> p.symbolicLinks()).orElse(java.util.Set.of());
                    }

                    public byte[] read(java.nio.file.Path path) throws java.io.IOException {
                        if (project.isEmpty())
                            throw new java.io.IOException("Project resources unavailable");
                        return project.orElseThrow().read(path);
                    }

                    public java.util.List<InstalledResource> installed() {
                        return context.installed().stream()
                                .map(r ->
                                        new InstalledResource(
                                                r.moduleProject(),
                                                r.modulePath(),
                                                r.name(),
                                                r.text()))
                                .toList();
                    }

                    public java.util.List<PublishedIndex> published() {
                        return context.published().stream()
                                .map(r -> new PublishedIndex(r.root(), r.text()))
                                .toList();
                    }
                };
        return fromFrontend(provider.resolveDocumentation(input, resources, locale, cancelled));
    }
}
