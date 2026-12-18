package p.studio.core.project.preferences;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import p.studio.api.preferences.ProjectActivityHistoryStore;
import p.studio.api.preferences.ProjectActivityRecord;
import p.studio.api.project.ProjectReference;

public final class JsonProjectActivityHistoryStore implements ProjectActivityHistoryStore {
    private final ObjectMapper mapper;

    public JsonProjectActivityHistoryStore(ObjectMapper mapper) {
        this.mapper = Objects.requireNonNull(mapper, "mapper").copy();
    }

    @Override
    public List<ProjectActivityRecord> load(ProjectReference projectReference) {
        final Path path = activitiesPath(projectReference);
        if (!Files.isRegularFile(path)) {
            return List.of();
        }
        try {
            final ProjectActivityRecord[] entries =
                    mapper.readValue(path.toFile(), ProjectActivityRecord[].class);
            return entries == null ? List.of() : List.copyOf(Arrays.asList(entries));
        } catch (IOException | RuntimeException ignored) {
            return List.of();
        }
    }

    @Override
    public void save(ProjectReference projectReference, List<ProjectActivityRecord> entries) {
        final Path path = activitiesPath(projectReference);
        try {
            Files.createDirectories(path.getParent());
            mapper.writerWithDefaultPrettyPrinter().writeValue(path.toFile(), List.copyOf(entries));
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private Path activitiesPath(ProjectReference projectReference) {
        return Objects.requireNonNull(projectReference, "projectReference")
                .rootPath()
                .resolve(".studio")
                .resolve("activities.json")
                .toAbsolutePath()
                .normalize();
    }
}
