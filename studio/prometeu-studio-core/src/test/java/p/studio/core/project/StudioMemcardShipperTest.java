package p.studio.core.project;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.packer.PackerWorkspaceService;
import p.packer.dtos.PackerPackExecutionSummaryDTO;
import p.packer.messages.*;
import p.studio.api.operation.*;
import p.studio.api.project.*;
import p.studio.core.shipper.*;

class StudioMemcardShipperTest {
    @TempDir Path root;
    final ObjectMapper mapper = new ObjectMapper();

    private StudioShipperService shipper(List<String> capabilities) {
        var packer =
                (PackerWorkspaceService)
                        Proxy.newProxyInstance(
                                PackerWorkspaceService.class.getClassLoader(),
                                new Class<?>[] {PackerWorkspaceService.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "validatePackWorkspace" ->
                                                    new ValidatePackWorkspaceResult(
                                                            PackerOperationStatus.SUCCESS,
                                                            "ready",
                                                            List.of());
                                            case "packWorkspace" ->
                                                    new PackWorkspaceResult(
                                                            PackerOperationStatus.SUCCESS,
                                                            "packed",
                                                            new PackerPackExecutionSummaryDTO(
                                                                    "test", 0, 0, List.of()));
                                            default -> throw new AssertionError(method.getName());
                                        });
        var executor =
                new OperationExecutor() {
                    public <R> OperationHandle<R> submit(String text, Callable<R> task) {
                        throw new AssertionError("direct prepare only");
                    }
                };
        return new StudioShipperService(
                        (project, logs) ->
                                new CompilerBuildGateway.CompilerBuildOutput(null, capabilities),
                        packer,
                        mapper,
                        executor)
                .withPackExecution((request, setup) ->
                        new PackWorkspaceResult(
                                PackerOperationStatus.SUCCESS,
                                "packed",
                                new PackerPackExecutionSummaryDTO("test", 0, 0, List.of())))
                .withManifestExecution((project, output, required, setup) -> {
                    var source =
                            mapper.readTree(project.rootPath().resolve("prometeu.json").toFile());
                    var manifest = mapper.createObjectNode();
                    manifest.put("cartridge_version", 2);
                    manifest.set("app_id", source.get("app_id"));
                    manifest.set("identity_sha256", source.get("identity_sha256"));
                    if (source.has("memcard_slots"))
                        manifest.set("memcard_slots", source.get("memcard_slots"));
                    Files.createDirectories(output);
                    Path path = output.resolve("manifest.json");
                    mapper.writeValue(path.toFile(), manifest);
                    return path;
                });
    }

    private ProjectReference project() {
        return new ProjectReference("Game", "1", "pbs", 1, ProjectTarget.Game, root);
    }

    String identity() {
        return "\"manifest_version\":2,\"app_id\":\"12345678-1234-4234-8234-1234deadbeef\",\"identity_sha256\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\"";
    }

    @Test
    void allCapabilityRequiresAndAcceptsMemcardSlots() throws Exception {
        var path = root.resolve("prometeu.json");
        Files.writeString(path, "{" + identity() + ",\"memcard_slots\":1}");
        var accepted = shipper(List.of("all")).prepareNow(project(), log -> {});
        assertTrue(accepted.success(), accepted.diagnostics().toString());
        Files.writeString(path, "{" + identity() + "}");
        var rejected = shipper(List.of("all")).prepareNow(project(), log -> {});
        assertFalse(rejected.success());
        assertTrue(rejected.diagnostics().stream().anyMatch(d -> d.contains("memcard_slots")));
    }

    @Test
    void transportsFullIdentityWithoutRewritingProject() throws Exception {
        for (int count : List.of(1, 64)) {
            var path = root.resolve("prometeu.json");
            Files.writeString(path, "{" + identity() + ",\"memcard_slots\":" + count + "}");
            var before = Files.readAllBytes(path);
            for (int repeat = 0; repeat < 2; repeat++) {
                var result = shipper(List.of("memcard")).prepareNow(project(), log -> {});
                assertTrue(result.success(), result.diagnostics().toString());
                var manifest = mapper.readTree(result.manifestPath().toFile());
                assertEquals(2, manifest.path("cartridge_version").intValue());
                assertEquals(
                        "12345678-1234-4234-8234-1234deadbeef",
                        manifest.path("app_id").textValue());
                assertEquals(
                        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                        manifest.path("identity_sha256").textValue());
                assertEquals(count, manifest.path("memcard_slots").intValue());
                assertArrayEquals(before, Files.readAllBytes(path));
            }
        }
    }

    @Test
    void rejectsMissingMalformedAndLegacyWithoutPublishingOrRewriting() throws Exception {
        var valid = mapper.readTree("{" + identity() + "}");
        var cases =
                new ArrayList<String>(List.of("{}", "{\"app_id\":1}", "{\"manifest_version\":1}"));
        for (var field : List.of("app_id", "identity_sha256", "manifest_version")) {
            var bad = ((ObjectNode) valid).deepCopy();
            bad.remove(field);
            cases.add(bad.toString());
            for (var value : List.of("null", "1", "\"bad\"")) {
                bad = ((ObjectNode) valid).deepCopy();
                bad.set(field, mapper.readTree(value));
                cases.add(bad.toString());
            }
        }
        for (var json : cases) {
            Files.writeString(root.resolve("prometeu.json"), json);
            var result = shipper(List.of()).prepareNow(project(), log -> {});
            assertFalse(result.success(), json);
            assertFalse(result.diagnostics().isEmpty());
            assertEquals(json, Files.readString(root.resolve("prometeu.json")));
            assertFalse(Files.exists(root.resolve("build/manifest.json")));
        }
    }
}
