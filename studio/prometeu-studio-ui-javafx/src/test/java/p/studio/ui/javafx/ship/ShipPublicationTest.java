package p.studio.ui.javafx.ship;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import p.studio.api.operation.OperationHandle;
import p.studio.api.preferences.RuntimeSettingsStore;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.project.ProjectReference;
import p.studio.api.shipper.Shipper;
import p.studio.api.shipper.ShipperLogEntry;
import p.studio.api.shipper.ShipperPreparationStatus;
import p.studio.api.shipper.ShipperPrepareResult;

class ShipPublicationTest {
    @SuppressWarnings("unchecked")
    private static <T> OperationHandle<T> completed(T value) {
        return (OperationHandle<T>)
                Proxy.newProxyInstance(
                        OperationHandle.class.getClassLoader(),
                        new Class<?>[] {OperationHandle.class},
                        (proxy, method, args) -> {
                            if (method.getName().equals("completion"))
                                return CompletableFuture.completedFuture(value);
                            throw new AssertionError(method.getName());
                        });
    }

    @Test
    void defaultRuntimeIsResolvedOnceAndUsedForBuildAndPublication() {
        var builtWith = new AtomicReference<ProjectLocalStudioSetup>();
        var publishedWith = new AtomicReference<ProjectLocalStudioSetup>();
        Shipper shipper =
                new Shipper() {
                    public void validateCover(ProjectReference project) {}

                    public OperationHandle<ShipperPrepareResult> prepare(
                            ProjectReference project, Consumer<ShipperLogEntry> sink) {
                        throw new AssertionError("effective setup must be supplied");
                    }

                    public OperationHandle<ShipperPrepareResult> prepare(
                            ProjectReference project,
                            ProjectLocalStudioSetup setup,
                            Consumer<ShipperLogEntry> sink) {
                        builtWith.set(setup);
                        return completed(
                                new ShipperPrepareResult(
                                        ShipperPreparationStatus.SUCCESS,
                                        List.of(),
                                        null,
                                        List.of(),
                                        List.of()));
                    }

                    public OperationHandle<Path> publish(
                            ProjectReference project,
                            ProjectLocalStudioSetup setup,
                            int revision,
                            CollectionDetails details) {
                        publishedWith.set(setup);
                        return completed(Path.of("game.pgc"));
                    }
                };
        RuntimeSettingsStore settings =
                new RuntimeSettingsStore() {
                    public String load() {
                        return "/runtime/default";
                    }

                    public void save(String value) {
                        throw new AssertionError();
                    }
                };
        var original = ProjectLocalStudioSetup.defaults();
        var output = Path.of("game.pgc");
        var result =
                ShipPublication.start(
                                shipper,
                                null,
                                original,
                                local ->
                                        new ProjectLocalStudioSetup(
                                                settings.resolve(local.prometeuRuntimePath()),
                                                local.editorIndentation(),
                                                local.agentIntegration(),
                                                local.memcardPath()),
                                Runnable::run,
                                null,
                                "build failed")
                        .toCompletableFuture()
                        .join();
        assertEquals(output, result);
        assertEquals("/runtime/default", builtWith.get().prometeuRuntimePath());
        assertSame(builtWith.get(), publishedWith.get());
    }

    @Test
    void invalidCoverStopsBeforeBuild() {
        Shipper shipper =
                new Shipper() {
                    public void validateCover(ProjectReference project) throws IOException {
                        throw new Shipper.InvalidCoverException();
                    }

                    public OperationHandle<ShipperPrepareResult> prepare(
                            ProjectReference project, Consumer<ShipperLogEntry> sink) {
                        throw new AssertionError("invalid cover must stop the build");
                    }
                };
        var result =
                ShipPublication.start(
                                shipper,
                                null,
                                ProjectLocalStudioSetup.defaults(),
                                local -> local,
                                Runnable::run,
                                null,
                                "build failed")
                        .toCompletableFuture();
        var failure = assertThrows(CompletionException.class, result::join);
        assertInstanceOf(Shipper.InvalidCoverException.class, failure.getCause());
    }
}
