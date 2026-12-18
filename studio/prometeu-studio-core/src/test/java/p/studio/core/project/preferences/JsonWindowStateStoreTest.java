package p.studio.core.project.preferences;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.preferences.WindowGeometry;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectTarget;

final class JsonWindowStateStoreTest {
    @TempDir Path tempDir;

    @Test
    void launcherAndTwoProjectsSurviveInterleavedWritesAndNewInstances() throws Exception {
        Path file = tempDir.resolve("windows.json");
        var mapper = new ObjectMapper();
        var a = new ProjectReference("A", "1", "pbs", 1, ProjectTarget.Game, tempDir.resolve("A"));
        var b = new ProjectReference("B", "1", "pbs", 1, ProjectTarget.Game, tempDir.resolve("B"));
        var ga = new WindowGeometry(-1000, 30, 900, 700, true);
        var gb = new WindowGeometry(80, 90, 1000, 720, false);
        var launcher = new WindowGeometry(40, 50, 960, 720, true);
        var store = new JsonWindowStateStore(file, mapper);
        var pool = Executors.newFixedThreadPool(3);
        try {
            var writes =
                    List.of(
                            pool.submit(() -> store.save(a, ga)),
                            pool.submit(() -> store.save(b, gb)),
                            pool.submit(() -> store.saveLauncher(launcher)));
            for (var write : writes) write.get();
        } finally {
            pool.shutdown();
        }
        var reopened = new JsonWindowStateStore(file, mapper);
        assertEquals(ga, reopened.load(a).orElseThrow());
        assertEquals(gb, reopened.load(b).orElseThrow());
        assertEquals(launcher, reopened.loadLauncher().orElseThrow());
    }

    @Test
    void persistsGeometryByNormalizedProjectRoot() {
        final Path storage = tempDir.resolve("window-state.json");
        final var project =
                new ProjectReference(
                        "main", "1", "pbs", 1, ProjectTarget.Game, tempDir.resolve("project"));
        final var geometry = new WindowGeometry(12, 34, 1280, 840, true);

        new JsonWindowStateStore(storage, new ObjectMapper()).save(project, geometry);

        assertEquals(
                geometry,
                new JsonWindowStateStore(storage, new ObjectMapper()).load(project).orElseThrow());
    }

    @Test
    void readsExistingFileWhileIgnoringLegacyLauncherState() throws Exception {
        final Path projectRoot = tempDir.resolve("project").toAbsolutePath().normalize();
        final Path storage = tempDir.resolve("window-state.json");
        Files.writeString(
                storage,
                """
                {
                  "launcher": {"x": 1, "y": 2, "width": 3, "height": 4, "maximized": false},
                  "projects": {
                    "%s": {"x": 10, "y": 20, "width": 900, "height": 700, "maximized": false}
                  }
                }
                """
                        .formatted(projectRoot.toString().replace("\\", "\\\\")));
        final var project =
                new ProjectReference("main", "1", "pbs", 1, ProjectTarget.Game, projectRoot);

        assertEquals(
                new WindowGeometry(10, 20, 900, 700, false),
                new JsonWindowStateStore(storage, new ObjectMapper()).load(project).orElseThrow());
    }
}
