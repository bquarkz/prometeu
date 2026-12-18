package p.studio.core.project.preferences;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.UncheckedIOException;
import java.nio.file.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.ai.AcpSettings;

class AgentSettingsStoreTest {
    @TempDir Path root;

    @Test
    void machineDefaultUsesStableLauncherWithoutNpx() {
        var settings =
                new JsonAgentSettingsStore(root.resolve("ai-settings.json"), new ObjectMapper())
                        .load();
        assertEquals(
                Path.of(System.getProperty("user.home"), ".prometeu-studio", "bin", "codex-acp")
                        .toString(),
                settings.executable());
        assertTrue(settings.arguments().isEmpty());
        assertFalse(Files.exists(root.resolve("ai-settings.json")));
    }

    @Test
    void globalSettingsSurviveRestartAndKeepLiteralArguments() {
        var file = root.resolve("state/ai-settings.json");
        var mapper = new ObjectMapper();
        var value =
                new AcpSettings(
                        "/path with spaces/codex-acp", List.of("literal $(text)", "two words"));
        new JsonAgentSettingsStore(file, mapper).save(value);
        assertEquals(value, new JsonAgentSettingsStore(file, mapper).load());
        assertFalse(Files.exists(root.resolve("project/.studio/setup.json")));
    }

    @Test
    void unreadablePreferencesAreReportedInsteadOfSilentlyReplacingConfiguration()
            throws Exception {
        var file = Files.writeString(root.resolve("ai-settings.json"), "{ invalid");
        assertThrows(
                UncheckedIOException.class,
                () -> new JsonAgentSettingsStore(file, new ObjectMapper()).load());
        assertEquals("{ invalid", Files.readString(file));
    }
}
