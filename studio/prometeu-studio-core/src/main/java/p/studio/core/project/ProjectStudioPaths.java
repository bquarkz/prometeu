package p.studio.core.project;

import java.nio.file.Path;
import java.util.Objects;
import p.studio.api.project.ProjectReference;

public final class ProjectStudioPaths {
    private ProjectStudioPaths() {}

    public static Path studioRoot(ProjectReference project) {
        return Objects.requireNonNull(project, "project")
                .rootPath()
                .resolve(".studio")
                .toAbsolutePath()
                .normalize();
    }

    public static Path activitiesPath(ProjectReference project) {
        return studioRoot(project).resolve("activities.json");
    }

    public static Path setupPath(ProjectReference project) {
        return studioRoot(project).resolve("setup.json");
    }

    public static Path statePath(ProjectReference project) {
        return studioRoot(project).resolve("state.json");
    }
}
