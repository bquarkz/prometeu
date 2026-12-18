package p.studio.core.project;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.project.ProjectReference;

public final class ProjectLocalStudioSetupStore {
    private final ObjectMapper mapper;

    public ProjectLocalStudioSetupStore(ObjectMapper mapper) {
        this.mapper =
                Objects.requireNonNull(mapper, "mapper")
                        .copy()
                        .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    }

    public ProjectLocalStudioSetup load(ProjectReference project) {
        final Path path = ProjectStudioPaths.setupPath(project);
        if (!Files.isRegularFile(path)) {
            return ProjectLocalStudioSetup.defaults();
        }
        try {
            final ProjectLocalStudioSetup loaded =
                    mapper.readValue(path.toFile(), ProjectLocalStudioSetup.class);
            return loaded == null ? ProjectLocalStudioSetup.defaults() : loaded;
        } catch (IOException | RuntimeException ignored) {
            return ProjectLocalStudioSetup.defaults();
        }
    }

    public void save(ProjectReference project, ProjectLocalStudioSetup setup) {
        final Path path = ProjectStudioPaths.setupPath(project);
        try {
            Files.createDirectories(path.getParent());
            mapper.writerWithDefaultPrettyPrinter()
                    .writeValue(path.toFile(), Objects.requireNonNull(setup, "setup"));
        } catch (IOException exception) {
            throw new IllegalStateException("unable to save project setup: " + path, exception);
        }
    }
}
