import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import p.studio.api.project.ScenePlayComposition;
import p.studio.compiler.irbackend.protobuf.RustBackendPipelineStage;
import p.studio.compiler.messages.BuilderPipelineConfig;
import p.studio.compiler.models.BuilderPipelineContext;
import p.studio.compiler.workspaces.BuilderPipelineService;
import p.studio.utilities.logs.LogAggregator;

/** Compiles the local lifecycle fixture through the production frontend and Rust backend. */
public final class SceneLifecycleProbe {
    public static void main(String[] args) throws Exception {
        var context = BuilderPipelineContext.fromConfig(new BuilderPipelineConfig(false, args[0]));
        context.scenePlay =
                new ScenePlayComposition(
                        args[3].equals("ready")
                                ? List.of(
                                        new ScenePlayComposition.Row("Control", true),
                                        new ScenePlayComposition.Row("Lab", true))
                                : args[3].equals("two")
                                ? List.of(
                                        new ScenePlayComposition.Row("Lab", true),
                                        new ScenePlayComposition.Row("Control", true))
                                : List.of(new ScenePlayComposition.Row("Lab", true)));
        BuilderPipelineService.INSTANCE
                .withBackend(new RustBackendPipelineStage(Path.of(args[1])))
                .compile(context, LogAggregator.empty());
        Files.write(Path.of(args[2]), context.bytecodeBytes);
    }
}
