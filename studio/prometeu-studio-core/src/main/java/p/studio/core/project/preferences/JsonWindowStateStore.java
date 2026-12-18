package p.studio.core.project.preferences;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import p.studio.api.preferences.WindowGeometry;
import p.studio.api.preferences.WindowStateStore;
import p.studio.api.project.ProjectReference;
import p.studio.core.project.AtomicProjectJson;

public final class JsonWindowStateStore implements WindowStateStore {
    private final Path storageFile;
    private final ObjectMapper mapper;

    public JsonWindowStateStore(Path storageFile, ObjectMapper mapper) {
        this.storageFile =
                Objects.requireNonNull(storageFile, "storageFile").toAbsolutePath().normalize();
        this.mapper = Objects.requireNonNull(mapper, "mapper").copy();
    }

    @Override
    public synchronized Optional<WindowGeometry> load(ProjectReference projectReference) {
        return Optional.ofNullable(loadFile().projects().get(projectKey(projectReference)));
    }

    @Override
    public synchronized void save(ProjectReference projectReference, WindowGeometry geometry) {
        final WindowStateFile current = loadFile();
        current.projects()
                .put(projectKey(projectReference), Objects.requireNonNull(geometry, "geometry"));
        AtomicProjectJson.write(storageFile, mapper, current.normalize());
    }

    @Override
    public synchronized Optional<WindowGeometry> loadLauncher() {
        return Optional.ofNullable(loadFile().launcher());
    }

    @Override
    public synchronized void saveLauncher(WindowGeometry geometry) {
        var current = loadFile();
        AtomicProjectJson.write(
                storageFile, mapper, new WindowStateFile(geometry, current.projects()));
    }

    private WindowStateFile loadFile() {
        if (!Files.isRegularFile(storageFile)) {
            return WindowStateFile.empty();
        }
        try {
            final WindowStateFile loaded =
                    mapper.readValue(storageFile.toFile(), WindowStateFile.class);
            return loaded == null ? WindowStateFile.empty() : loaded.normalize();
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private String projectKey(ProjectReference projectReference) {
        return Objects.requireNonNull(projectReference, "projectReference")
                .rootPath()
                .toAbsolutePath()
                .normalize()
                .toString();
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record WindowStateFile(WindowGeometry launcher, Map<String, WindowGeometry> projects) {
        private static WindowStateFile empty() {
            return new WindowStateFile(null, new LinkedHashMap<>());
        }

        private WindowStateFile normalize() {
            return new WindowStateFile(
                    launcher,
                    projects == null ? new LinkedHashMap<>() : new LinkedHashMap<>(projects));
        }
    }
}
