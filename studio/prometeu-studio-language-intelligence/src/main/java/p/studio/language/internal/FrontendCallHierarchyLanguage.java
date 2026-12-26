package p.studio.language.internal;

import java.util.ArrayList;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import p.studio.compiler.services.FrontendCallHierarchyProvider;
import p.studio.compiler.services.FrontendDeclarationSnapshot;
import p.studio.compiler.services.FrontendDeclarationTarget;
import p.studio.compiler.services.FrontendHighlightSnapshot;
import p.studio.language.api.CallHierarchyEdge;
import p.studio.language.api.CallHierarchyLanguage;
import p.studio.language.api.CallHierarchyResult;
import p.studio.language.api.DeclarationSnapshot;
import p.studio.language.api.DeclarationStatus;
import p.studio.language.api.DeclarationTarget;
import p.studio.language.api.DeclarationTargetKind;

record FrontendCallHierarchyLanguage(FrontendCallHierarchyProvider provider)
        implements CallHierarchyLanguage {
    @Override
    public CallHierarchyResult resolve(DeclarationSnapshot snapshot, BooleanSupplier cancelled) {
        var input = snapshot.sources();
        var sources = new ArrayList<p.studio.compiler.services.FrontendSourceDocument>();
        for (var source : input.sources()) {
            if (cancelled.getAsBoolean()) throw new CancellationException();
            sources.add(FrontendHighlightLanguage.source(source));
        }
        var result =
                provider.resolve(
                        new FrontendDeclarationSnapshot(
                                new FrontendHighlightSnapshot(
                                        FrontendHighlightLanguage.source(input.document()),
                                        sources,
                                        input.contextIdentity()),
                                snapshot.offsetUtf16(),
                                snapshot.contextComplete()),
                        cancelled);
        var edges = new ArrayList<CallHierarchyEdge>();
        for (var edge : result.edges()) {
            if (cancelled.getAsBoolean()) throw new CancellationException();
            edges.add(
                    new CallHierarchyEdge(
                            target(edge.caller()), target(edge.callee()), target(edge.site())));
        }
        if (cancelled.getAsBoolean()) throw new CancellationException();
        return new CallHierarchyResult(
                DeclarationStatus.valueOf(result.status().name()),
                result.roots().stream().map(FrontendCallHierarchyLanguage::target).toList(),
                edges);
    }

    private static DeclarationTarget target(FrontendDeclarationTarget target) {
        return new DeclarationTarget(
                target.sourceKey(),
                target.startUtf16(),
                target.endUtf16(),
                target.label(),
                DeclarationTargetKind.valueOf(target.kind().name()));
    }
}
