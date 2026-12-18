package p.studio.app.packer;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.packer.Packer;
import p.packer.PackerWorkspaceService;
import p.packer.messages.*;
import p.studio.api.preferences.RuntimeSettingsStore;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.compiler.irbackend.protobuf.RustBackendPipelineStage;
import p.studio.compiler.messages.BuilderPipelineConfig;
import p.studio.compiler.models.BuilderPipelineContext;
import p.studio.compiler.models.IRBackend;
import p.studio.compiler.source.identifiers.ModuleId;
import p.studio.utilities.logs.LogAggregator;

class NativePackInstalledTest {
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

    private PackerWorkspaceService workspace(boolean failPublication) {
        return (PackerWorkspaceService)
                Proxy.newProxyInstance(
                        getClass().getClassLoader(),
                        new Class[] {PackerWorkspaceService.class},
                        (proxy, method, args) -> {
                            if (method.getName().equals("withProject"))
                                return ((Callable<?>) args[1]).call();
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

    @Test
    void configuredRealCliPacksThroughStudioAdapterWhenAvailable() throws Exception {
        assumeFalse(System.getProperty("os.name").startsWith("Windows"));
        String installation = System.getProperty("studio.test.runtimeInstall");
        assertNotNull(installation);
        assertFalse(installation.isBlank());
        Path project = root.resolve("project");
        Files.createDirectories(project.resolve("assets/.prometeu"));
        Files.createDirectories(project.resolve("assets/.library/wav"));
        Files.createDirectories(project.resolve("assets/music"));
        Files.createDirectories(project.resolve("sources"));
        Path wav =
                Path.of(
                        System.getProperty("studio.test.studioRoot"),
                        "prometeu-packer/prometeu-packer-v1/src/test/resources/fixtures/audio/mono.wav");
        Files.copy(wav, project.resolve("sources/original.wav"));
        Files.createSymbolicLink(project.resolve("sources/linked.wav"), Path.of("original.wav"));
        String id = "12345678-1234-4234-8234-123456789abc";
        Files.writeString(
                project.resolve("assets/.library/wav/" + id + ".json"),
                "{\"id\":\"" + id + "\",\"path\":\"sources/linked.wav\"}");
        Files.writeString(
                project.resolve("assets/.prometeu/index.json"),
                "{\"schema_version\":1,\"assets\":[{\"asset_id\":1,\"asset_uuid\":\"music-uuid\",\"root\":\"music\",\"included_in_build\":true}]}");
        Files.writeString(
                project.resolve("assets/music/asset.json"),
                "{\"schema_version\":1,\"asset_uuid\":\"music-uuid\",\"name\":\"music\",\"type\":\"music_bank\",\"output\":{\"format\":\"MUSIC/bank_v1\",\"codec\":\"NONE\"},\"preload\":{\"enabled\":true},\"artifacts\":[{\"file\":\"music.json\",\"index\":0}]}");
        Files.writeString(
                project.resolve("assets/music/music.json"),
                "{\"name\":\"music\",\"duration_ticks\":3840,\"track_count\":1,\"samples\":[{\"source_id\":\""
                        + id
                        + "\",\"codec\":\"PCM16_LE\"}]}");
        var result =
                new NativePackExecution(settings(), new ObjectMapper(), workspace(false))
                        .pack(
                                new PackWorkspaceRequest(new PackerProjectContext("game", project)),
                                new ProjectLocalStudioSetup(installation, null));
        assertEquals(PackerOperationStatus.SUCCESS, result.status(), result.summary());
        assertEquals(4, result.result().emittedArtifacts().size());
        assertEquals(1, result.result().packedAssetCount());
        assertArrayEquals(
                new byte[] {'A', 'S', 'P', 'A'},
                Arrays.copyOf(Files.readAllBytes(project.resolve("build/assets.pa")), 4));
    }

    @Test
    void realWorkspaceAndNativeCliPackTheBeaconAssets() throws Exception {
        String installation = System.getProperty("studio.test.runtimeInstall");
        assertNotNull(installation);
        assertFalse(installation.isBlank());
        Path source = Path.of(System.getProperty("studio.test.workshop"));
        Path project = root.resolve("beacon");
        try (var paths = Files.walk(source)) {
            for (Path path : paths.toList()) {
                Path target = project.resolve(source.relativize(path));
                if (Files.isDirectory(path)) Files.createDirectories(target);
                else Files.copy(path, target);
            }
        }
        var mapper = new ObjectMapper();
        try (var packer = Packer.bootstrap(mapper, event -> {})) {
            var result =
                    new NativePackExecution(settings(), mapper, packer.workspaceService())
                            .pack(
                                    new PackWorkspaceRequest(
                                            new PackerProjectContext("beacon", project)),
                                    new ProjectLocalStudioSetup(installation, null));
            assertEquals(PackerOperationStatus.SUCCESS, result.status(), result.summary());
            assertEquals(3, result.result().packedAssetCount());
            byte[] digest =
                    MessageDigest.getInstance("SHA-256")
                            .digest(Files.readAllBytes(project.resolve("build/assets.pa")));
            assertEquals(
                    "5879d4511e5280f0daf3d6442be260306b8cfd14b92d5a39a08edbfd3210a6ff",
                    HexFormat.of().formatHex(digest));
        }
    }

    @Test
    void nativeCompilerReturnsStructuredFailureThroughStudioAdapter() {
        Path executable =
                Path.of(System.getProperty("studio.test.runtimeInstall"), "prometeu")
                        .toAbsolutePath();
        var ctx =
                BuilderPipelineContext.fromConfig(
                        new BuilderPipelineConfig(false, root.toString()));
        ctx.irBackend = IRBackend.builder().entryPointModuleId(new ModuleId(0)).build();
        var issues = new RustBackendPipelineStage(executable).run(ctx, LogAggregator.with(s -> {}));
        assertTrue(issues.hasErrors());
        var issue = issues.asCollection().iterator().next();
        assertNotEquals("RUST_BACKEND_OPERATION_FAILURE", issue.getCode());
        assertNotNull(issue.getContext().parameters().get("path"));
        assertNotEquals(0, issue.getContext().parameters().get("exitStatus"));
        assertNull(ctx.bytecodeBytes);
    }
}
