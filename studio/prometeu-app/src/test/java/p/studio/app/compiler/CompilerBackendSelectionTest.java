package p.studio.app.compiler;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.automation.BuildSelection;
import p.studio.api.preferences.RuntimeSettingsStore;
import p.studio.api.project.*;
import p.studio.core.shipper.CompilerBuildFailure;

class CompilerBackendSelectionTest {
    @TempDir Path root;

    private ProjectReference project(String name) {
        return new ProjectReference(name, "1", "pbs", 1, ProjectTarget.Game, root.resolve(name));
    }

    private ProjectLocalStudioSetup setup(Path path) {
        return new ProjectLocalStudioSetup(path.toString(), null);
    }

    @Test
    void missingRuntimeIsStructuredFailure() {
        var adapter = new CompilerBuildGatewayAdapter();
        var failure =
                assertThrows(
                        CompilerBuildFailure.class,
                        () -> adapter.compile(project("a"), ignored -> {}));
        assertEquals(
                "STUDIO_COMPILER_RUNTIME_UNAVAILABLE",
                failure.issues().getFirst().toMap().get("code"));
        assertEquals(
                "infrastructure-failure", failure.issues().getFirst().toMap().get("failureKind"));
    }

    @Test
    void legacyBackendPropertyCannotSelectJava() {
        String previous = System.getProperty("prometeu.compiler.backend");
        try {
            System.setProperty("prometeu.compiler.backend", "java");
            var failure =
                    assertThrows(
                            CompilerBuildFailure.class,
                            () ->
                                    new CompilerBuildGatewayAdapter()
                                            .compile(project("a"), ignored -> {}));
            assertEquals(
                    "STUDIO_COMPILER_RUNTIME_UNAVAILABLE",
                    failure.issues().getFirst().toMap().get("code"));
        } finally {
            if (previous == null) System.clearProperty("prometeu.compiler.backend");
            else System.setProperty("prometeu.compiler.backend", previous);
        }
    }

    @Test
    void projectOverridesAndMachineDefaultAreResolvedPerConcurrentRequest() throws Exception {
        Path machine = root.resolve("machine"),
                first = root.resolve("first"),
                second = root.resolve("second");
        RuntimeSettingsStore store =
                new RuntimeSettingsStore() {
                    public String load() {
                        return machine.toString();
                    }

                    public void save(String value) {}
                };
        var adapter = new CompilerBuildGatewayAdapter(null, store);
        try (var pool = Executors.newFixedThreadPool(3)) {
            var tasks =
                    List.of(first, second, machine).stream()
                            .map(path ->
                                    pool.submit(() -> {
                                        var selection = BuildSelection.productionBuild();
                                        var local =
                                                path.equals(machine)
                                                        ? ProjectLocalStudioSetup.defaults()
                                                        : setup(path);
                                        return assertThrows(
                                                        CompilerBuildFailure.class,
                                                        () ->
                                                                adapter.compile(
                                                                        project(
                                                                                path.getFileName()
                                                                                        .toString()),
                                                                        selection,
                                                                        root,
                                                                        ignored -> {},
                                                                        false,
                                                                        local))
                                                .getMessage();
                                    }))
                            .toList();
            assertTrue(tasks.get(0).get().contains(first.toString()));
            assertTrue(tasks.get(1).get().contains(second.toString()));
            assertTrue(tasks.get(2).get().contains(machine.toString()));
        }
    }
}
