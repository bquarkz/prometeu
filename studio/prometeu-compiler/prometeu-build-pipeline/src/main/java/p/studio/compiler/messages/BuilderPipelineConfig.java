package p.studio.compiler.messages;

import java.nio.file.Path;
import p.studio.compiler.utilities.SourceProviderFactory;

public record BuilderPipelineConfig(
        boolean explain,
        String rootProjectPath,
        String vmProfile,
        SourceProviderFactory sourceProviderFactory,
        String buildTargetId,
        Path outputDirectory) {
    public BuilderPipelineConfig(
            boolean explain,
            String rootProjectPath,
            String vmProfile,
            SourceProviderFactory factory,
            String buildTargetId) {
        this(explain, rootProjectPath, vmProfile, factory, buildTargetId, null);
    }

    public BuilderPipelineConfig(
            boolean explain,
            String rootProjectPath,
            String vmProfile,
            SourceProviderFactory factory) {
        this(explain, rootProjectPath, vmProfile, factory, "production", null);
    }

    public BuilderPipelineConfig(final boolean explain, final String rootProjectPath) {
        this(explain, rootProjectPath, "core-v1", SourceProviderFactory.filesystem());
    }

    public BuilderPipelineConfig(
            final boolean explain, final String rootProjectPath, final String vmProfile) {
        this(explain, rootProjectPath, vmProfile, SourceProviderFactory.filesystem());
    }

    public BuilderPipelineConfig {
        buildTargetId = buildTargetId == null ? "production" : buildTargetId;
        if (!buildTargetId.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}"))
            throw new IllegalArgumentException("Invalid build target ID");
        vmProfile = vmProfile == null || vmProfile.isBlank() ? "core-v1" : vmProfile;
        sourceProviderFactory =
                sourceProviderFactory == null
                        ? SourceProviderFactory.filesystem()
                        : sourceProviderFactory;
    }
}
