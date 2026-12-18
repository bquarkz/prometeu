package p.studio.ui.javafx.ship;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.function.Function;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.project.ProjectReference;
import p.studio.api.shipper.Shipper;

final class ShipPublication {
    private ShipPublication() {}

    static CompletionStage<Path> start(
            Shipper shipper,
            ProjectReference project,
            ProjectLocalStudioSetup original,
            Function<ProjectLocalStudioSetup, ProjectLocalStudioSetup> resolveSetup,
            Executor executor,
            Shipper.CollectionDetails details,
            String buildFailure) {
        return CompletableFuture.supplyAsync(
                        () -> {
                            try {
                                shipper.validateCover(project);
                            } catch (IOException error) {
                                throw new CompletionException(error);
                            }
                            return resolveSetup.apply(original);
                        },
                        executor)
                .thenCompose(effective ->
                        shipper.prepare(project, effective, ignored -> {})
                                .completion()
                                .thenCompose(result -> {
                                    if (result == null || !result.success()) {
                                        return CompletableFuture.failedFuture(
                                                new IllegalStateException(buildFailure));
                                    }
                                    return shipper.publish(project, effective, 1, details)
                                            .completion();
                                }));
    }
}
