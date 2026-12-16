import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import p.studio.compiler.irbackend.protobuf.RustBackendPipelineStage;
import p.studio.core.project.ScenePlayCompositionFiles;
import p.studio.compiler.messages.BuilderPipelineConfig;
import p.studio.compiler.models.BuilderPipelineContext;
import p.studio.compiler.workspaces.BuilderPipelineService;
import p.studio.utilities.logs.LogAggregator;

/** Runs the production build entrypoint, including the selected backend. */
public final class PbsBackendTimingProbe {
    public static void main(String[] args) throws Exception {
        var context = BuilderPipelineContext.fromConfig(new BuilderPipelineConfig(false, args[0]));
        if (Files.isDirectory(Path.of(args[0], "scenes")))
            context.scenePlay = ScenePlayCompositionFiles.read(Path.of(args[0]));
        var timings = new LinkedHashMap<String, Long>();
        var service = BuilderPipelineService.INSTANCE.withBackend(new RustBackendPipelineStage(Path.of(args[2]), timings::put));
        var logs = LogAggregator.with(System.err::println);
        long start = System.nanoTime();
        service.build(context, logs);
        long nanos = System.nanoTime() - start;
        Files.write(Path.of(args[3]), context.bytecodeBytes);
        System.out.println(nanos + " " + timings.getOrDefault("serialize", 0L) + " "
                + timings.getOrDefault("process", 0L) + " " + timings.getOrDefault("retrieve", 0L));
    }
}
