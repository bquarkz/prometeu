package p.studio.core.session;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import p.studio.api.session.ProjectLanguageService;

/** Keeps asset-reference analysis available while editor language features are deferred. */
final class ProjectAssetLanguageFacade implements ProjectLanguageService {
    private final ProjectLanguageService delegate;

    ProjectAssetLanguageFacade(ProjectLanguageService delegate) {
        this.delegate = delegate;
    }

    @Override
    public CompletionStage<Result> query(Request request) {
        return CompletableFuture.failedFuture(
                new IllegalStateException("Editor language service is unavailable"));
    }

    @Override
    public CompletionStage<AssetRelocation> relocateAsset(
            int assetId, String newAddress, BooleanSupplier cancelled) {
        return delegate.relocateAsset(assetId, newAddress, cancelled);
    }
}
