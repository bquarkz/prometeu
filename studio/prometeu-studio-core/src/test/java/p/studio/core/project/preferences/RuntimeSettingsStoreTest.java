package p.studio.core.project.preferences;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RuntimeSettingsStoreTest {
    @TempDir Path root;

    private Path installation(String name) throws Exception {
        Path path = Files.createDirectories(root.resolve(name));
        Path executable =
                Files.writeString(
                        path.resolve(
                                System.getProperty("os.name").startsWith("Windows")
                                        ? "prometeu-runtime.exe"
                                        : "prometeu-runtime"),
                        "fixture");
        assertTrue(executable.toFile().setExecutable(true));
        return path;
    }

    @Test
    void defaultSurvivesRestartAndExplicitInvalidOverrideNeverFallsBack() throws Exception {
        Path path = root.resolve("settings.json"),
                global = installation("global"),
                specific = installation("specific");
        var store = new JsonRuntimeSettingsStore(path, new ObjectMapper());
        assertNull(store.load());
        assertThrows(IllegalArgumentException.class, () -> store.resolve(null));
        store.save(global.toString());
        var reopened = new JsonRuntimeSettingsStore(path, new ObjectMapper());
        assertEquals(global.toString(), reopened.resolve(null));
        assertEquals(specific.toString(), reopened.resolve(specific.toString()));
        assertThrows(
                IllegalArgumentException.class,
                () -> reopened.resolve(root.resolve("missing").toString()));
        assertEquals(global.toString(), reopened.load());
        reopened.save(null);
        assertNull(store.load());
    }

    @Test
    void failedUpdatePreservesPriorDefault() throws Exception {
        var store = new JsonRuntimeSettingsStore(root.resolve("settings.json"), new ObjectMapper());
        String path = installation("good").toString();
        store.save(path);
        assertThrows(
                IllegalArgumentException.class,
                () -> store.save(root.resolve("invalid").toString()));
        assertEquals(path, store.load());
    }
}
