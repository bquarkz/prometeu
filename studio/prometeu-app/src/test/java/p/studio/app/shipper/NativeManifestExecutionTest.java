package p.studio.app.shipper;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.nio.file.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.preferences.RuntimeSettingsStore;
import p.studio.api.project.*;

class NativeManifestExecutionTest {
    @TempDir Path root;

    @Test
    void invokesConfiguredCliAndPreservesArguments() throws Exception {
        assumeFalse(System.getProperty("os.name").startsWith("Windows"));
        Path install = root.resolve("installation"),
                project = root.resolve("project"),
                output = project.resolve("build");
        Files.createDirectories(install);
        Files.createDirectories(output);
        Path cli = install.resolve("prometeu");
        Files.writeString(
                cli,
                "#!/bin/sh\nprintf '%s\\n' \"$@\" > '"
                        + root.resolve("args")
                        + "'\nwhile [ $# -gt 0 ]; do if [ \"$1\" = --output ]; then out=$2; break; fi; shift; done\nprintf '{}' > \"$out/manifest.json\"\n");
        assertTrue(cli.toFile().setExecutable(true));
        var settings =
                new RuntimeSettingsStore() {
                    public String load() {
                        return install.toString();
                    }

                    public void save(String value) {}
                };
        var reference =
                new ProjectReference("Test Game", "1.0", "pbs", 1, ProjectTarget.Game, project);
        assertEquals(
                output.resolve("manifest.json"),
                new NativeManifestExecution(settings)
                        .prepare(reference, output, List.of("asset", "scene"), null));
        assertEquals(
                List.of(
                        "prepare-cartridge",
                        "--project",
                        project.toString(),
                        "--output",
                        output.toString(),
                        "--title",
                        "Test Game",
                        "--app-version",
                        "1.0",
                        "--app-mode",
                        "Game",
                        "--capability",
                        "asset",
                        "--capability",
                        "scene"),
                Files.readAllLines(root.resolve("args")));
    }
}
