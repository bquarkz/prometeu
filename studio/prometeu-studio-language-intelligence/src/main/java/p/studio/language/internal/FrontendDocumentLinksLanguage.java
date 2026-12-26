package p.studio.language.internal;

import java.util.ArrayList;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import p.studio.compiler.services.FrontendDocumentLinksProvider;
import p.studio.compiler.services.FrontendHighlightSnapshot;
import p.studio.language.api.DeclarationStatus;
import p.studio.language.api.DeclarationTarget;
import p.studio.language.api.DeclarationTargetKind;
import p.studio.language.api.DocumentLink;
import p.studio.language.api.DocumentLinksLanguage;
import p.studio.language.api.DocumentLinksResult;
import p.studio.language.api.HighlightSnapshot;

record FrontendDocumentLinksLanguage(FrontendDocumentLinksProvider provider)
        implements DocumentLinksLanguage {
    @Override
    public DocumentLinksResult resolve(HighlightSnapshot snapshot, BooleanSupplier cancelled) {
        var input =
                new FrontendHighlightSnapshot(
                        FrontendHighlightLanguage.source(snapshot.document()),
                        snapshot.sources().stream().map(FrontendHighlightLanguage::source).toList(),
                        snapshot.contextIdentity());
        var result = provider.resolve(input, cancelled);
        var links = new ArrayList<DocumentLink>();
        for (var link : result.links()) {
            if (cancelled.getAsBoolean()) throw new CancellationException();
            var target = link.target();
            links.add(
                    new DocumentLink(
                            link.startUtf16(),
                            link.endUtf16(),
                            new DeclarationTarget(
                                    target.sourceKey(),
                                    target.startUtf16(),
                                    target.endUtf16(),
                                    target.label(),
                                    DeclarationTargetKind.valueOf(target.kind().name()))));
        }
        if (cancelled.getAsBoolean()) throw new CancellationException();
        return new DocumentLinksResult(DeclarationStatus.valueOf(result.status().name()), links);
    }
}
