package p.studio.app.packer;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.packer.PackerWorkspaceService;
import p.packer.messages.*;
import p.packer.services.PackerProjectWriteCoordinator;
import p.studio.api.preferences.RuntimeSettingsStore;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.project.SceneTilemap;
import p.studio.api.project.SceneTilemap.Cell;
import p.studio.core.project.ProjectSceneFiles;

class NativePackExecutionTest {
    @TempDir Path root;

    private RuntimeSettingsStore settings() {
        return new RuntimeSettingsStore() {
            @Override
            public String load() {
                return root.resolve("wrong").toString();
            }

            @Override
            public void save(String value) {}
        };
    }

    private static String quote(Path path) {
        return "'" + path.toString().replace("'", "'\\''") + "'";
    }

    private PackerWorkspaceService workspace(boolean failPublication) {
        return workspace(failPublication, null);
    }

    private PackerWorkspaceService workspace(
            boolean failPublication, PackerProjectWriteCoordinator coordinator) {
        return (PackerWorkspaceService)
                Proxy.newProxyInstance(
                        getClass().getClassLoader(),
                        new Class[] {PackerWorkspaceService.class},
                        (proxy, method, args) -> {
                            if (method.getName().equals("withProject"))
                                return coordinator == null
                                        ? ((Callable<?>) args[1]).call()
                                        : coordinator.execute(
                                                (PackerProjectContext) args[0],
                                                (Callable<?>) args[1]);
                            if (method.getName().equals("validatePackWorkspace"))
                                return new ValidatePackWorkspaceResult(
                                        PackerOperationStatus.SUCCESS, "valid", List.of());
                            if (method.getName().equals("publishWorkspaceFiles")) {
                                if (failPublication)
                                    throw new IllegalStateException("publication failed");
                                var request = (PublishWorkspaceFilesRequest) args[0];
                                for (var edit : request.edits()) {
                                    Path destination =
                                            request.project().rootPath().resolve(edit.path());
                                    Files.createDirectories(destination.getParent());
                                    Files.write(destination, edit.content());
                                }
                                return null;
                            }
                            throw new AssertionError(method);
                        });
    }

    private void script(Path installation, String body) throws Exception {
        Files.createDirectories(installation);
        Path executable = installation.resolve("prometeu");
        Files.writeString(executable, "#!/bin/sh\n" + body + "\n");
        assertTrue(executable.toFile().setExecutable(true));
    }

    @Test
    void invokesConfiguredCliAndPreservesPackArgumentsAndArtifacts() throws Exception {
        assumeFalse(System.getProperty("os.name").startsWith("Windows"));
        Path install = root.resolve("installation"),
                project = root.resolve("project"),
                output = project.resolve("build");
        Files.createDirectories(output);
        script(
                install,
                "printf '%s\\n' \"$@\" > "
                        + quote(root.resolve("arguments"))
                        + "\n"
                        + "while [ $# -gt 0 ]; do if [ \"$1\" = --output ]; then out=$2; break; fi; shift; done\n"
                        + "mkdir -p \"$out\"\nfor f in assets.pa asset_table.json preload.json asset_table_metadata.json; do printf x > \"$out/$f\"; done\n"
                        + "printf '%s' '{\"status\":\"SUCCESS\",\"summary\":\"packed\",\"packedAssetCount\":3,\"diagnostics\":[]}'");
        var execution = new NativePackExecution(settings(), new ObjectMapper(), workspace(false));
        var capacity =
                new PackCapacityContract(
                        "profile", "a".repeat(64), Map.of("GLYPH", 16, "SOUNDS", 8));
        var request =
                new PackWorkspaceRequest(
                        new PackerProjectContext("game", project), output, capacity, 100L);
        var result = execution.pack(request, new ProjectLocalStudioSetup(install.toString(), null));
        assertEquals(PackerOperationStatus.SUCCESS, result.status(), result.summary());
        assertEquals(3, result.result().packedAssetCount());
        assertEquals(4, result.result().emittedArtifacts().size());
        var args = Files.readAllLines(root.resolve("arguments"));
        assertEquals("pack", args.get(0));
        assertEquals("--project", args.get(1));
        assertNotEquals(project.toString(), args.get(2));
        assertEquals("--output", args.get(3));
        assertEquals(Path.of(args.get(2)).resolve("build").toString(), args.get(4));
        assertEquals(
                List.of(
                        "--capacity-profile",
                        "profile",
                        "--capacity-executable-sha256",
                        "a".repeat(64),
                        "--capacity-limit",
                        "GLYPH=16",
                        "--capacity-limit",
                        "SOUNDS=8",
                        "--sound-decoded-byte-limit",
                        "100"),
                args.subList(5, args.size()));
    }

    @Test
    void packsSceneTilemapsInSnapshotWithoutPublishingDerivedSources() throws Exception {
        assumeFalse(System.getProperty("os.name").startsWith("Windows"));
        Path install = root.resolve("installation"), project = root.resolve("project");
        var registry = project.resolve("assets/.prometeu/index.json");
        Files.createDirectories(registry.getParent());
        var bank = UUID.randomUUID();
        Files.writeString(
                registry,
                "{\"schema_version\":1,\"next_asset_id\":2,\"assets\":[{\"asset_id\":1,\"asset_uuid\":\""
                        + bank
                        + "\",\"root\":\"glyph\",\"included_in_build\":true}]}");
        var before = Files.readString(registry);
        var scene = ProjectSceneFiles.create(project, "Map");
        var map =
                new SceneTilemap(
                        UUID.randomUUID(),
                        "Map",
                        bank,
                        16,
                        0,
                        0,
                        0,
                        1,
                        1,
                        List.of(new Cell(-1, 2, "wall", "p", false, false)));
        scene.replaceTilemaps(List.of(), List.of(map));
        var capturedScene = Files.readString(project.resolve("scenes/Map.json"));
        var newer =
                new SceneTilemap(
                        map.id(),
                        map.name(),
                        map.glyphBank(),
                        map.tileSize(),
                        map.layer(),
                        map.x(),
                        map.y(),
                        map.parallaxX(),
                        map.parallaxY(),
                        List.of(new Cell(-1, 2, "newer", "p", false, false)));
        scene.replaceTilemaps(List.of(map), List.of(newer));
        script(
                install,
                "while [ $# -gt 0 ]; do if [ \"$1\" = --project ]; then project=$2; fi; if [ \"$1\" = --output ]; then out=$2; fi; shift; done\n"
                        + "cp \"$project/assets/__scene_tilemaps/"
                        + map.id()
                        + "/scene-bank.pack-request.json\" "
                        + quote(root.resolve("request.json"))
                        + "\n"
                        + "mkdir -p \"$out\"; for f in assets.pa asset_table.json preload.json asset_table_metadata.json; do printf x > \"$out/$f\"; done\n"
                        + "printf '%s' '{\"status\":\"SUCCESS\",\"summary\":\"packed\",\"packedAssetCount\":1,\"diagnostics\":[]}'");
        var result =
                new NativePackExecution(settings(), new ObjectMapper(), workspace(false))
                        .pack(
                                new PackWorkspaceRequest(new PackerProjectContext("game", project)),
                                new ProjectLocalStudioSetup(install.toString(), null),
                                Map.of(Path.of("scenes/Map.json"), capturedScene));
        assertEquals(PackerOperationStatus.SUCCESS, result.status(), result.summary());
        var request = new ObjectMapper().readTree(root.resolve("request.json").toFile());
        assertEquals(
                bank.toString(), request.path("layers").get(0).path("glyph_bank_uuid").asText());
        assertEquals(
                "wall",
                request.path("layers").get(0).path("tiles").get(0).path("artifact_id").asText());
        assertEquals(before, Files.readString(registry));
        assertTrue(Files.readString(project.resolve("scenes/Map.json")).contains("newer"));
        assertFalse(Files.exists(project.resolve("assets/__scene_tilemaps")));
    }

    @Test
    void failurePreservesStructuredDiagnosticsAndNeverFallsBack() throws Exception {
        assumeFalse(System.getProperty("os.name").startsWith("Windows"));
        Path install = root.resolve("installation"), project = root.resolve("project");
        Files.createDirectories(project);
        script(
                install,
                "printf '%s' '{\"status\":\"PARTIAL\",\"summary\":\"invalid bank\",\"diagnostics\":[{\"severity\":\"ERROR\",\"category\":\"BUILD\",\"code\":\"BANK_BAD\",\"message\":\"bad bank\",\"blocking\":true,\"context\":{\"assetId\":7}}]}'\nexit 1");
        var result =
                new NativePackExecution(settings(), new ObjectMapper(), workspace(false))
                        .pack(
                                new PackWorkspaceRequest(new PackerProjectContext("game", project)),
                                new ProjectLocalStudioSetup(install.toString(), null));
        assertEquals(PackerOperationStatus.PARTIAL, result.status());
        assertEquals("BANK_BAD", result.diagnostics().getFirst().code());
        assertEquals(7, result.diagnostics().getFirst().context().get("assetId"));
        assertTrue(result.result().emittedArtifacts().isEmpty());
    }

    @Test
    void failedPublicationLeavesPreviousOutputUntouched() throws Exception {
        assumeFalse(System.getProperty("os.name").startsWith("Windows"));
        Path install = root.resolve("installation"),
                project = root.resolve("project"),
                output = project.resolve("build");
        Files.createDirectories(output);
        Files.writeString(output.resolve("assets.pa"), "previous");
        script(
                install,
                "while [ $# -gt 0 ]; do if [ \"$1\" = --output ]; then out=$2; break; fi; shift; done\n"
                        + "mkdir -p \"$out\"\nfor f in assets.pa asset_table.json preload.json asset_table_metadata.json; do printf x > \"$out/$f\"; done\n"
                        + "printf '%s' '{\"status\":\"SUCCESS\",\"summary\":\"packed\",\"packedAssetCount\":0,\"diagnostics\":[]}'");
        var result =
                new NativePackExecution(settings(), new ObjectMapper(), workspace(true))
                        .pack(
                                new PackWorkspaceRequest(new PackerProjectContext("game", project)),
                                new ProjectLocalStudioSetup(install.toString(), null));
        assertEquals(PackerOperationStatus.FAILED, result.status());
        assertTrue(result.summary().contains("publication failed"));
        assertEquals("previous", Files.readString(output.resolve("assets.pa")));
    }

    @Test
    void changedAssetAfterCapturePublishesTheCapturedSnapshot() throws Exception {
        assumeFalse(System.getProperty("os.name").startsWith("Windows"));
        Path install = root.resolve("installation"),
                project = root.resolve("project"),
                output = project.resolve("build");
        Files.createDirectories(project.resolve("assets"));
        Files.createDirectories(output);
        Files.writeString(project.resolve("assets/input"), "first");
        Files.writeString(output.resolve("assets.pa"), "previous");
        script(
                install,
                "touch "
                        + quote(root.resolve("started"))
                        + "\nwhile [ ! -f "
                        + quote(root.resolve("release"))
                        + " ]; do sleep 0.02; done\n"
                        + "while [ $# -gt 0 ]; do if [ \"$1\" = --project ]; then project=$2; fi; if [ \"$1\" = --output ]; then out=$2; fi; shift; done\n"
                        + "mkdir -p \"$out\"\ncat \"$project/assets/input\" > \"$out/assets.pa\"\nfor f in asset_table.json preload.json asset_table_metadata.json; do printf x > \"$out/$f\"; done\n"
                        + "printf '%s' '{\"status\":\"SUCCESS\",\"summary\":\"packed\",\"diagnostics\":[]}'");
        var executor = Executors.newSingleThreadExecutor();
        try {
            var future =
                    executor.submit(() ->
                            new NativePackExecution(
                                            settings(), new ObjectMapper(), workspace(false))
                                    .pack(
                                            new PackWorkspaceRequest(
                                                    new PackerProjectContext("game", project)),
                                            new ProjectLocalStudioSetup(install.toString(), null)));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!Files.exists(root.resolve("started")) && System.nanoTime() < deadline)
                Thread.sleep(10);
            assertTrue(Files.exists(root.resolve("started")), "native process did not start");
            Files.writeString(project.resolve("assets/input"), "changed");
            Files.createFile(root.resolve("release"));
            var result = future.get(10, TimeUnit.SECONDS);
            assertEquals(PackerOperationStatus.SUCCESS, result.status());
            assertEquals("first", Files.readString(output.resolve("assets.pa")));
            assertEquals("changed", Files.readString(project.resolve("assets/input")));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void cooperativeProjectWriteWaitsUntilNativePackAndPublicationFinish() throws Exception {
        assumeFalse(System.getProperty("os.name").startsWith("Windows"));
        Path install = root.resolve("installation"), project = root.resolve("project");
        Files.createDirectories(project);
        script(
                install,
                "touch "
                        + quote(root.resolve("started"))
                        + "\nwhile [ ! -f "
                        + quote(root.resolve("release"))
                        + " ]; do sleep 0.02; done\n"
                        + "while [ $# -gt 0 ]; do if [ \"$1\" = --output ]; then out=$2; break; fi; shift; done\n"
                        + "mkdir -p \"$out\"\nfor f in assets.pa asset_table.json preload.json asset_table_metadata.json; do printf x > \"$out/$f\"; done\n"
                        + "printf '%s' '{\"status\":\"SUCCESS\",\"summary\":\"packed\",\"diagnostics\":[]}'");
        var executor = Executors.newSingleThreadExecutor();
        try (var coordinator = new PackerProjectWriteCoordinator()) {
            var context = new PackerProjectContext("game", project);
            var pack =
                    executor.submit(() ->
                            new NativePackExecution(
                                            settings(),
                                            new ObjectMapper(),
                                            workspace(false, coordinator))
                                    .pack(
                                            new PackWorkspaceRequest(context),
                                            new ProjectLocalStudioSetup(install.toString(), null)));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!Files.exists(root.resolve("started")) && System.nanoTime() < deadline)
                Thread.sleep(10);
            assertTrue(Files.exists(root.resolve("started")));
            var write =
                    coordinator.submit(
                            context,
                            () -> {
                                Files.writeString(project.resolve("edit"), "done");
                                return null;
                            });
            assertThrows(TimeoutException.class, () -> write.get(100, TimeUnit.MILLISECONDS));
            Files.createFile(root.resolve("release"));
            assertEquals(PackerOperationStatus.SUCCESS, pack.get(10, TimeUnit.SECONDS).status());
            write.get(10, TimeUnit.SECONDS);
            assertEquals("done", Files.readString(project.resolve("edit")));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void safeAudioSourceSymlinkIsCopiedAndEscapingLinkIsRejected() throws Exception {
        assumeFalse(System.getProperty("os.name").startsWith("Windows"));
        Path install = root.resolve("installation"), project = root.resolve("project");
        Files.createDirectories(project.resolve("sources"));
        Files.writeString(project.resolve("sources/original.wav"), "sample");
        Files.createSymbolicLink(project.resolve("sources/linked.wav"), Path.of("original.wav"));
        script(
                install,
                "while [ $# -gt 0 ]; do if [ \"$1\" = --project ]; then project=$2; fi; if [ \"$1\" = --output ]; then out=$2; fi; shift; done\n"
                        + "[ \"$(cat \"$project/sources/linked.wav\")\" = sample ] || exit 9\n"
                        + "mkdir -p \"$out\"\nfor f in assets.pa asset_table.json preload.json asset_table_metadata.json; do printf x > \"$out/$f\"; done\n"
                        + "printf '%s' '{\"status\":\"SUCCESS\",\"summary\":\"packed\",\"diagnostics\":[]}'");
        var execution = new NativePackExecution(settings(), new ObjectMapper(), workspace(false));
        var request = new PackWorkspaceRequest(new PackerProjectContext("game", project));
        var setup = new ProjectLocalStudioSetup(install.toString(), null);
        assertEquals(PackerOperationStatus.SUCCESS, execution.pack(request, setup).status());
        Files.delete(project.resolve("sources/linked.wav"));
        Files.writeString(root.resolve("external.wav"), "outside");
        Files.createSymbolicLink(
                project.resolve("sources/linked.wav"), root.resolve("external.wav"));
        var blocked = execution.pack(request, setup);
        assertEquals(PackerOperationStatus.FAILED, blocked.status());
        assertTrue(blocked.summary().contains("escapes its authorized root"));
    }
}
