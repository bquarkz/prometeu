package p.studio.test;

import java.nio.file.Files;
import java.nio.file.Path;
import p.studio.compiler.irbackend.protobuf.RustBackendPipelineStage;
import p.studio.compiler.workspaces.BuilderPipelineService;

/** Compiler pipeline using the explicitly selected installed native backend. */
public final class InstalledBackendPipeline {
    private InstalledBackendPipeline() {}

    public static BuilderPipelineService create() {
        String install = System.getProperty("studio.test.runtimeInstall", "");
        if (install.isBlank())
            throw new IllegalStateException("studio.test.runtimeInstall is required");
        String name =
                System.getProperty("os.name").startsWith("Windows") ? "prometeu.exe" : "prometeu";
        Path executable = Path.of(install).resolve(name).toAbsolutePath().normalize();
        if (!Files.isRegularFile(executable) || !Files.isExecutable(executable))
            throw new IllegalStateException("Runtime CLI not found: " + executable);
        return BuilderPipelineService.INSTANCE.withBackend(
                new RustBackendPipelineStage(executable));
    }
}
