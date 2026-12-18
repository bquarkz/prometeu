package p.studio.api.assets.animation;

import java.nio.file.Path;
import java.util.function.Function;
import p.studio.api.project.ProjectReference;

/** Task adapter resolves the project only after existing session authority admission. */
public interface AnimationTasks {
    AnimationService.Response execute(
            Path root, String taskId, Function<ProjectReference, AnimationService.Request> request);
}
