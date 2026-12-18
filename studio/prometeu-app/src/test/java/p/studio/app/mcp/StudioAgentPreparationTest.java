package p.studio.app.mcp;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StudioAgentPreparationTest {
    @TempDir Path temporary;

    @Test
    void preservesUnrelatedTomlAndRejectsUserOwnedOrEditedEntry() throws Exception {
        var preparation =
                new StudioAgentPreparation(
                        temporary.resolve("Application Support/Studio"), new ObjectMapper());
        String entry = preparation.entry(temporary.toRealPath());
        String custom =
                "# keep exactly\napproval_policy = \"on-request\"\n[mcp_servers.custom]\ncommand = \"custom\"\n";
        String merged = StudioAgentPreparation.merge(custom, entry);
        assertTrue(merged.startsWith(custom));
        assertEquals(merged, StudioAgentPreparation.merge(merged, entry));
        assertFalse(merged.contains("credential"));
        assertFalse(merged.contains("connection.json"));
        assertThrows(
                Exception.class,
                () ->
                        StudioAgentPreparation.merge(
                                "[mcp_servers.prometeu_studio]\ncommand=\"mine\"\n", entry));
        assertThrows(
                Exception.class,
                () ->
                        StudioAgentPreparation.merge(
                                merged.replace(
                                        "startup_timeout_sec = 20", "startup_timeout_sec = 30"),
                                entry));
        String updated =
                StudioAgentPreparation.merge(
                        merged, preparation.entry(temporary.resolve("another project")));
        assertTrue(updated.startsWith(custom));
        assertTrue(updated.contains("another project"));
    }

    @Test
    void codexToolApprovalSurvivesReadinessChecksAndLauncherUpdates() throws Exception {
        var root = temporary.toRealPath();
        var installation = root.resolve("installation");
        var executable = installation.resolve("current/runtime/bin/java");
        Files.createDirectories(executable.getParent());
        Files.createFile(executable);
        assertTrue(executable.toFile().setExecutable(true));
        var preparation = new StudioAgentPreparation(installation, new ObjectMapper());
        var entry = preparation.entry(root);
        var managed = StudioAgentPreparation.merge("", entry);
        String approval =
                "\n[mcp_servers.prometeu_studio.tools.studio_control_acquire]\napproval_mode = \"approve\"\n";
        String end = "# End Studio managed MCP entry\n";
        var config = Files.createDirectory(root.resolve(".codex")).resolve("config.toml");
        for (String withApproval :
                List.of(managed.replace(end, approval + end), managed + approval)) {
            Files.writeString(config, withApproval);
            assertTrue(preparation.status(root).ready());
            assertEquals(withApproval, StudioAgentPreparation.merge(withApproval, entry));
            var updated = preparation.entry(root.resolve("moved"));
            var migrated = StudioAgentPreparation.merge(withApproval, updated);
            assertTrue(migrated.contains(updated));
            assertTrue(migrated.contains(approval));
            assertEquals(migrated, StudioAgentPreparation.merge(migrated, updated));
            assertThrows(
                    Exception.class,
                    () ->
                            StudioAgentPreparation.merge(
                                    withApproval.replace(
                                            "startup_timeout_sec = 20", "startup_timeout_sec = 40"),
                                    entry));
        }
    }

    @Test
    void absentInstallationReportsIncompleteAndDoesNotModifyClientConfig() throws Exception {
        Files.writeString(temporary.resolve("prometeu.json"), "{}");
        Files.createDirectory(temporary.resolve(".codex"));
        Path config = temporary.resolve(".codex/config.toml");
        Files.writeString(config, "# preserve\n");
        var preparation =
                new StudioAgentPreparation(temporary.resolve("missing"), new ObjectMapper());
        var result = preparation.prepare(temporary);
        assertFalse(result.ready());
        assertEquals("# preserve\n", Files.readString(config));
        assertTrue(result.message().contains("Studio installation is missing"));
        assertTrue(result.message().contains(":prometeu-app:stageStudioInstallation"));
        assertTrue(result.message().contains("-Dstudio.installationRoot"));
        assertFalse(Files.exists(temporary.resolve(".studio/mcp")));
        assertEquals(result, preparation.status(temporary.toRealPath()));
    }
}
