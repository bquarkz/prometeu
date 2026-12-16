package p.studio.compiler.models;

import p.studio.compiler.FrontendRegistryService;
import p.studio.compiler.backend.bytecode.BytecodeModule;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.services.FrontendProvider;
import p.studio.compiler.backend.irvm.IRVMProgram;
import p.studio.compiler.messages.BuilderPipelineConfig;
import p.studio.compiler.source.tables.FileTable;
import p.studio.compiler.utilities.SourceProviderFactory;

import java.nio.file.Path;
import java.util.Optional;
import java.util.function.Function;

public class BuilderPipelineContext {
    public final BuilderPipelineConfig config;
    public final SourceProviderFactory sourceProviderFactory;
    public final Function<String, Optional<FrontendProvider>> frontendResolver;

    public p.animation.GlyphBankLayoutSource glyphBankLayoutSource;
    public p.studio.api.project.ScenePlayComposition scenePlay;
    /** Ephemeral selection for a verified runtime paired with generated ScenePlay. */
    public boolean experimentalNativeScene;
    /** Language services may analyze source while authored ROM projections are incomplete. */
    public boolean allowIncompleteAuthoring;
    public Path rootProjectPathCanon;
    public ResolvedWorkspace resolvedWorkspace;

    public FileTable fileTable;
    public FESurfaceContext assetSurface;
    public IRBackend irBackend;
    public IRVMProgram irvm;
    public IRVMProgram optimizedIrvm;
    public BytecodeModule bytecodeModule;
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

    public static BuilderPipelineContext fromConfig(BuilderPipelineConfig config,
            Function<String, Optional<FrontendProvider>> frontendResolver) {
        return new BuilderPipelineContext(config, frontendResolver);
    }
}
