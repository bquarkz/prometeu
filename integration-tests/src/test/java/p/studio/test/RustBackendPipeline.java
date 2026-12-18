package p.studio.test;

import java.nio.file.Path;
import java.util.List;
import p.studio.compiler.irbackend.protobuf.RustBackendPipelineStage;
import p.studio.compiler.workspaces.BuilderPipelineService;

/** Rust backend used by pipeline qualification fixtures. */
public final class RustBackendPipeline {
    private RustBackendPipeline() {}

    public static BuilderPipelineService create() {
        var executable = System.getProperty("prometeu.test.rustBackendExecutable");
        if (executable == null || executable.isBlank()) {
            throw new IllegalStateException(
                    "Set -PrustBackendExecutable to the Rust compiler executable");
        }
        return BuilderPipelineService.INSTANCE.withBackend(
                List.of(new RustBackendPipelineStage(Path.of(executable))));
    }
}
