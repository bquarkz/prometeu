package p.studio.app.assets;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.packer.Packer;
import p.studio.api.project.ScenePlayComposition;
import p.studio.compiler.messages.BuilderPipelineConfig;
import p.studio.compiler.models.BuilderPipelineContext;
import p.studio.compiler.workspaces.BuilderPipelineService;
import p.studio.utilities.logs.LogAggregator;

class BeaconCameraIntegrationTest {
    @TempDir Path project;

    @Test
    void beaconSceneCompilesWithTheCoreCameraAndItsFollowBehaviour() throws Exception {
        var source = Path.of("../test-projects/beacon-workshop").toRealPath();
        for (var name : List.of("prometeu.json", "src", "assets", "scenes", "prefabs")) {
            try (var paths = Files.walk(source.resolve(name))) {
                for (var path : paths.toList()) {
                    var target = project.resolve(source.relativize(path));
                    if (Files.isDirectory(path)) Files.createDirectories(target);
                    else Files.copy(path, target);
                }
            }
        }
        try (var packer = Packer.bootstrap(new ObjectMapper(), ignored -> {})) {
            var context =
                    BuilderPipelineContext.fromConfig(
                            new BuilderPipelineConfig(false, project.toString()));
            context.glyphBankLayoutSource =
                    new PackerGlyphBankLayouts(packer.workspaceService(), new ObjectMapper());
            context.scenePlay =
                    new ScenePlayComposition(
                            List.of(new ScenePlayComposition.Row("Beacon Workshop", true)));
            context.experimentalNativeScene = true;
            var snapshot = BuilderPipelineService.INSTANCE.analyze(context, LogAggregator.empty());
            assertFalse(
                    snapshot.diagnostics().stream().anyMatch(issue -> issue.isError()),
                    () ->
                            snapshot.diagnostics().stream()
                                    .map(issue -> issue.getCode() + ": " + issue.getMessage())
                                    .toList()
                                    .toString());
            assertNotNull(snapshot.irBackend());
        }
    }
}
