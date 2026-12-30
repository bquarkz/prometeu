package p.studio.compiler.models;

import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import p.animation.GlyphBankLayoutSource;
import p.studio.api.project.ScenePlayComposition;
import p.studio.compiler.FrontendRegistryService;
import p.studio.compiler.messages.BuilderPipelineConfig;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.services.FrontendProvider;
import p.studio.compiler.source.tables.FileTable;
import p.studio.compiler.utilities.SourceProviderFactory;

public class BuilderPipelineContext {
    public final BuilderPipelineConfig config;
    public final SourceProviderFactory sourceProviderFactory;
    public final Function<String, Optional<FrontendProvider>> frontendResolver;

    public GlyphBankLayoutSource glyphBankLayoutSource;
    public ScenePlayComposition scenePlay;
    public Map<Path, String> capturedScenes;

    /** Ephemeral selection for a verified runtime paired with generated ScenePlay. */
    public boolean experimentalNativeScene;

    /** Language services may analyze source while authored ROM projections are incomplete. */
    public boolean allowIncompleteAuthoring;

    public Path rootProjectPathCanon;
    public ResolvedWorkspace resolvedWorkspace;

    public FileTable fileTable;
    public FESurfaceContext assetSurface;
    public IRBackend irBackend;
    public byte[] bytecodeBytes;
    public Path bytecodeArtifactPath;

    private BuilderPipelineContext(
            final BuilderPipelineConfig config,
            Function<String, Optional<FrontendProvider>> frontendResolver) {
        this.config = config;
        this.sourceProviderFactory = config.sourceProviderFactory();
        this.frontendResolver = frontendResolver;
    }

    public static BuilderPipelineContext fromConfig(final BuilderPipelineConfig config) {
        return fromConfig(config, FrontendRegistryService::getProvider);
    }

    public static BuilderPipelineContext fromConfig(
            BuilderPipelineConfig config,
            Function<String, Optional<FrontendProvider>> frontendResolver) {
        return new BuilderPipelineContext(config, frontendResolver);
    }
}
