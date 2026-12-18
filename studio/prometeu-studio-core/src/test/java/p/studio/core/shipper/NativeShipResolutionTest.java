package p.studio.core.shipper;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.packer.PackerWorkspaceService;
import p.studio.api.preferences.RuntimeSettingsStore;
import p.studio.api.project.*;
import p.studio.core.support.ControlledOperations;

class NativeShipResolutionTest {
    @TempDir Path root;

    @Test
    void publicationUsesGlobalInstallationAndProjectOverride() throws Exception {
        assumeFalse(System.getProperty("os.name").startsWith("Windows"));
        Path global = root.resolve("global"), override = root.resolve("override");
        for (Path dir : List.of(global, override)) {
            Files.createDirectories(dir);
            Path executable = dir.resolve("prometeu");
            Files.writeString(
                    executable,
                    "#!/bin/sh\nprintf '%s' '"
                            + dir.getFileName()
                            + "' > '"
                            + root.resolve("selected")
                            + "'\n");
            assertTrue(executable.toFile().setExecutable(true));
        }
        var settings =
                new RuntimeSettingsStore() {
                    public String load() {
                        return global.toString();
                    }

                    public void save(String value) {}
                };
        var operations = new ControlledOperations();
        var workspace =
                (PackerWorkspaceService)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class[] {PackerWorkspaceService.class},
                                (p, m, a) -> {
                                    throw new AssertionError(m);
                                });
        var service =
                new StudioShipperService(
                                (p, l) ->
                                        new CompilerBuildGateway.CompilerBuildOutput(
                                                null, List.of()),
                                workspace,
                                new ObjectMapper(),
                                operations)
                        .withRuntimeResolver(settings::resolve);
        var project = new ProjectReference("Test", "1", "pbs", 1, ProjectTarget.Game, root);
        for (String path : new String[] {null, override.toString()}) {
            var operation =
                    service.publish(project, new ProjectLocalStudioSetup(path, null), 1, null);
            operations.last.finish();
            operation.completion().toCompletableFuture().join();
            assertEquals(
                    path == null ? "global" : "override",
                    Files.readString(root.resolve("selected")));
        }
    }
}
