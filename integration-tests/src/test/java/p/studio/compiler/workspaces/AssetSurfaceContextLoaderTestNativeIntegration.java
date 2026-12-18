package p.studio.compiler.workspaces;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ScenePlayComposition;
import p.studio.compiler.messages.BuilderPipelineConfig;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.models.BuilderPipelineContext;
import p.studio.compiler.models.FrontendSpec;
import p.studio.compiler.services.FrontendPhaseService;
import p.studio.compiler.services.FrontendProvider;
import p.studio.compiler.synth.SyntheticFrontendProvider;
import p.studio.test.RustBackendPipeline;
import p.studio.utilities.logs.LogAggregator;

class AssetSurfaceContextLoaderTestNativeIntegration {

    @TempDir Path tempDir;

    @Test
    void pipelineUsesTheResolvedProviderForBothProjectionAndCompilation() throws IOException {
        writeAuthoredAsset();
        Files.writeString(
                tempDir.resolve("prometeu.json"),
                """
                {"name":"synthetic","version":"1.0.0","language":"synth","stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}
                """);
        Files.createDirectory(tempDir.resolve("src"));
        var delegate = new SyntheticFrontendProvider();
        var play = new ScenePlayComposition(List.of(new ScenePlayComposition.Row("Level", true)));
        var projected = FESurfaceContext.empty();
        var projections = new AtomicInteger();
        var resolutions = new AtomicInteger();
        var provider =
                new FrontendProvider() {
                    @Override
                    public FrontendSpec specification() {
                        return delegate.specification();
                    }

                    @Override
                    public FrontendPhaseService compiler() {
                        return (request, diagnostics, logs, issues) -> {
                            assertSame(projected, request.feSurfaceContext());
                            return delegate.compiler().compile(request, diagnostics, logs, issues);
                        };
                    }

                    @Override
                    public FESurfaceContext projectAuthoredRom(
                            Path projectRoot, FESurfaceContext surface) {
                        projections.incrementAndGet();
                        assertEquals("CustomModel", surface.assets().getFirst().romModel());
                        assertSame(play, surface.scenePlay());
                        return projected;
                    }
                };
        var context =
                BuilderPipelineContext.fromConfig(
                        new BuilderPipelineConfig(false, tempDir.toString()),
                        language -> {
                            resolutions.incrementAndGet();
                            assertEquals("synth", language);
                            return Optional.of(provider);
                        });

        context.scenePlay = play;
        RustBackendPipeline.create().compile(context, LogAggregator.empty());

        assertEquals(1, resolutions.get());
        assertEquals(1, projections.get());
        assertSame(provider, context.resolvedWorkspace.frontendProvider());
        assertTrue(delegate.syntheticCompiler().invoked());
    }

    private void assertUnsupportedProjection(AssetSurfaceContextLoader.AssetReadException failure) {
        assertEquals("E_ROM_AUTHORING", failure.code());
        assertTrue(
                failure.getMessage()
                        .contains("Frontend synth does not provide a ROM authoring adapter"));
    }

    private void writeAuthoredAsset() throws IOException {
        var registry = Files.createDirectories(tempDir.resolve("assets/.prometeu"));
        Files.writeString(
                registry.resolve("index.json"),
                """
                {"assets":[{"asset_id":3,"root":"custom"}]}
                """);
        var asset = Files.createDirectories(tempDir.resolve("assets/custom"));
        Files.writeString(
                asset.resolve("asset.json"),
                """
                {"type":"rom","model":"CustomModel","authoring":{"name":"record"}}
                """);
    }
}
