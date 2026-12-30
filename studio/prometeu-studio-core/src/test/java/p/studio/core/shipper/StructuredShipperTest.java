package p.studio.core.shipper;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import p.packer.*;
import p.packer.dtos.PackerDiagnosticDTO;
import p.packer.dtos.PackerPackValidationAssetDTO;
import p.packer.messages.*;
import p.packer.messages.diagnostics.PackerDiagnosticCategory;
import p.packer.messages.diagnostics.PackerDiagnosticSeverity;
import p.studio.api.automation.BuildSelection;
import p.studio.api.diagnostic.DiagnosticValues;
import p.studio.api.diagnostic.StudioDiagnostic;
import p.studio.api.execution.ExecutionLogEntry;
import p.studio.api.execution.ExecutionLogQuery;
import p.studio.api.operation.*;
import p.studio.api.project.*;
import p.studio.api.shipper.*;
import p.studio.core.assets.PackExecution;
import p.studio.core.execution.DefaultExecutionSession;
import p.studio.core.project.ProjectAccessRegistry;
import p.studio.core.project.ProjectSceneFiles;

class StructuredShipperTest {
    @TempDir Path root;

    @Test
    void compilerAndPackReceiveSameCapturedScenesAfterLaterEdit() throws Exception {
        Files.writeString(
                root.resolve("prometeu.json"),
                "{\"manifest_version\":2,\"app_id\":\"12345678-1234-4234-8234-1234deadbeef\",\"identity_sha256\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\"}");
        var scene = ProjectSceneFiles.create(root, "Lab");
        var scenePath = root.resolve("scenes/Lab.json");
        var captured = Map.of(Path.of("scenes/Lab.json"), Files.readString(scenePath));
        var received = new AtomicReference<Map<Path, String>>();
        var access = new ProjectAccessRegistry();
        var registration = access.register(root, () -> null);
        access.registerSceneCapture(root, () -> captured);
        var compiler =
                new CompilerBuildGateway() {
                    @Override
                    public CompilerBuildOutput compile(
                            ProjectReference project, Consumer<String> log) {
                        throw new AssertionError("Expected captured Scene build");
                    }

                    @Override
                    public CompilerBuildOutput compile(
                            ProjectReference project,
                            BuildSelection selection,
                            Path output,
                            Consumer<String> log,
                            boolean nativeScene,
                            ProjectLocalStudioSetup setup,
                            Map<Path, String> scenes) {
                        assertEquals(captured, scenes);
                        scene.add(null, "later", "Later");
                        return new CompilerBuildOutput(null, List.of());
                    }
                };
        var packer =
                (PackerWorkspaceService)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class[] {PackerWorkspaceService.class},
                                (proxy, method, args) -> {
                                    if (method.getName().equals("validatePackWorkspace"))
                                        return new ValidatePackWorkspaceResult(
                                                PackerOperationStatus.SUCCESS, "valid", List.of());
                                    throw new AssertionError(method.getName());
                                });
        var execution =
                new PackExecution() {
                    @Override
                    public PackWorkspaceResult pack(
                            PackWorkspaceRequest request, ProjectLocalStudioSetup setup) {
                        throw new AssertionError("Expected captured Scene pack");
                    }

                    @Override
                    public PackWorkspaceResult pack(
                            PackWorkspaceRequest request,
                            ProjectLocalStudioSetup setup,
                            Map<Path, String> scenes) {
                        received.set(scenes);
                        throw new IllegalStateException("Pack inspected");
                    }
                };
        var executor =
                new OperationExecutor() {
                    @Override
                    public <R> OperationHandle<R> submit(String summary, Callable<R> work) {
                        throw new AssertionError();
                    }
                };
        try {
            var service =
                    new StudioShipperService(compiler, packer, new ObjectMapper(), executor, access)
                            .withPackExecution(execution);
            service.prepareNow(project(), ignored -> {});
            assertEquals(captured, received.get());
            assertTrue(Files.readString(scenePath).contains("later"));
        } finally {
            registration.unsubscribe();
        }
    }

    @Test
    void compilerLevelsAndComponentsBecomeStructuredLogFields() {
        var session = new DefaultExecutionSession();
        try {
            for (var message :
                    List.of(
                            "[DEBUG] Walking source root [ src ]",
                            "[INFO] [DEPS]: dependency completed successfully",
                            "[WARN] [BUILD]: warning",
                            "[ERR] failure",
                            "[TRACE] detail",
                            "[BUILD] plain"))
                session.appendShipperLog(StudioShipperService.compilerLog(message, root));
            var rows = session.queryLogs(ExecutionLogQuery.all()).entries();
            assertEquals(
                    List.of("DEBUG", "INFO", "WARN", "ERROR", "TRACE", "INFO"),
                    rows.stream().map(row -> row.severity().name()).toList());
            assertEquals(
                    List.of(
                            "Walking source root [ src ]",
                            "dependency completed successfully",
                            "warning",
                            "failure",
                            "detail",
                            "plain"),
                    rows.stream().map(ExecutionLogEntry::message).toList());
            assertEquals("DEPS", rows.get(1).event().properties().get("component").value());
            assertEquals("BUILD", rows.get(2).event().properties().get("component").value());
        } finally {
            session.close();
        }
    }

    @Test
    void compilerMessagesShortenOnlyPathsInsideTheProject() {
        String path = root.toAbsolutePath().normalize().toString();
        String original = "[DEBUG] Walking source root [ " + path + "/src ]";
        var entry = StudioShipperService.compilerLog(original, root);
        assertEquals("Walking source root [ ./src ]", entry.message());
        assertEquals(
                "Walking source root [ " + path + "/src ]",
                entry.event().properties().get("originalText").value());
        assertEquals(
                "src/main.pbs",
                StudioShipperService.displayPath(root, root.resolve("src/main.pbs")));
        assertEquals(
                path + "-other/file",
                StudioShipperService.relativeMessage(path + "-other/file", root));
    }

    StudioShipperService shipper(CompilerBuildGateway compiler, boolean cancelPack) {
        var packer =
                (PackerWorkspaceService)
                        Proxy.newProxyInstance(
                                PackerWorkspaceService.class.getClassLoader(),
                                new Class[] {PackerWorkspaceService.class},
                                (proxy, method, args) -> {
                                    if (method.getName().equals("validatePackWorkspace")) {
                                        if (cancelPack)
                                            throw new CancellationException(
                                                    "pack validation cancelled");
                                        return new ValidatePackWorkspaceResult(
                                                PackerOperationStatus.FAILED,
                                                "failed without assets",
                                                List.of());
                                    }
                                    throw new AssertionError(
                                            "No subsequent stage is allowed: " + method.getName());
                                });
        var executor =
                new OperationExecutor() {
                    public <R> OperationHandle<R> submit(String summary, Callable<R> work) {
                        throw new AssertionError();
                    }
                };
        return new StudioShipperService(compiler, packer, new ObjectMapper(), executor);
    }

    ProjectReference project() {
        return new ProjectReference("case", "1", "pbs", 1, ProjectTarget.Game, root);
    }

    @Test
    void publicationUsesVersionedCartridgeBuildAndRejectsUnsafeVersion() throws Exception {
        var first = new ProjectReference("My Game", "1.0.0", "pbs", 1, ProjectTarget.Game, root);
        var second = new ProjectReference("My Game", "1.0.1", "pbs", 1, ProjectTarget.Game, root);
        assertEquals(
                root.resolve("cartridge/build/v1.0.0/my-game.pgc"),
                StudioShipperService.publicationPath(first));
        assertEquals(
                root.resolve("cartridge/build/v1.0.1/my-game.pgc"),
                StudioShipperService.publicationPath(second));
        var invalid =
                new ProjectReference("My Game", "../escape", "pbs", 1, ProjectTarget.Game, root);
        assertThrows(IOException.class, () -> StudioShipperService.publicationPath(invalid));
    }

    @Test
    void defaultCoverIsSharedAndCustomCoverIsCreatedOnlyOnRequest() throws Exception {
        var service =
                shipper(
                        (project, sink) ->
                                new CompilerBuildGateway.CompilerBuildOutput(null, List.of()),
                        false);
        assertFalse(service.coverStatus(project()).custom());
        service.validateCover(project());
        assertFalse(Files.exists(root.resolve("cartridge/cover.png")));
        var path = service.createCover(project());
        assertTrue(service.coverStatus(project()).custom());
        var image = ImageIO.read(path.toFile());
        assertEquals(192, image.getWidth());
        assertEquals(256, image.getHeight());
        assertFalse(image.getColorModel().hasAlpha());
        byte[] bytes = Files.readAllBytes(path);
        service.createCover(project());
        assertArrayEquals(bytes, Files.readAllBytes(path));
        service.validateCover(project());
        var wrongSize = new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB);
        ImageIO.write(wrongSize, "png", path.toFile());
        assertThrows(IOException.class, () -> service.validateCover(project()));
        var transparent = new BufferedImage(192, 256, BufferedImage.TYPE_INT_ARGB);
        ImageIO.write(transparent, "png", path.toFile());
        assertThrows(IOException.class, () -> service.validateCover(project()));
    }

    @Test
    void failedPackerWithEmptyAssetsCannotApproveAndKeepsCompilerWarning() throws Exception {
        Files.writeString(
                root.resolve("prometeu.json"),
                "{\"manifest_version\":2,\"app_id\":\"12345678-1234-4234-8234-1234deadbeef\",\"identity_sha256\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\"}");
        var warning =
                StudioDiagnostic.fromMap(
                        DiagnosticValues.issue("ORIGINAL_WARNING", "WARNING", "warning"));
        var service =
                shipper(
                        (project, sink) ->
                                new CompilerBuildGateway.CompilerBuildOutput(
                                        null,
                                        List.of(),
                                        List.of(warning),
                                        Map.of("analysisId", "original")),
                        false);
        var result = service.prepareNow(project(), ignored -> {});
        assertEquals(ShipperPreparationStatus.FAILED, result.status());
        assertEquals("rejected", result.summary().get("validationStatus"));
        assertEquals(
                List.of("ORIGINAL_WARNING", "PACKER_BUILD"),
                result.issues().stream().map(StudioDiagnostic::code).toList());
        assertTrue(result.summary().toString().contains("not-run"));
        assertFalse(Files.exists(root.resolve("build/manifest.json")));
    }

    @Test
    void packerDiagnosticPreservesAssetEvidenceAndNeverInventsBankIdentity() throws Exception {
        Files.writeString(
                root.resolve("prometeu.json"),
                "{\"manifest_version\":2,\"app_id\":\"12345678-1234-4234-8234-1234deadbeef\",\"identity_sha256\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\"}");
        var diagnostic =
                new PackerDiagnosticDTO(
                        PackerDiagnosticSeverity.ERROR,
                        PackerDiagnosticCategory.STRUCTURAL,
                        "invalid asset",
                        root.resolve("evidence.json"),
                        true);
        var asset =
                new PackerPackValidationAssetDTO(
                        42, "fixture", root.resolve("assets/fixture.json"), 1, List.of(diagnostic));
        var packer =
                (PackerWorkspaceService)
                        Proxy.newProxyInstance(
                                PackerWorkspaceService.class.getClassLoader(),
                                new Class[] {PackerWorkspaceService.class},
                                (proxy, method, args) -> {
                                    if (method.getName().equals("validatePackWorkspace"))
                                        return new ValidatePackWorkspaceResult(
                                                PackerOperationStatus.FAILED,
                                                "blocked",
                                                List.of(asset));
                                    throw new AssertionError(method.getName());
                                });
        var executor =
                new OperationExecutor() {
                    public <R> OperationHandle<R> submit(String summary, Callable<R> work) {
                        throw new AssertionError();
                    }
                };
        var service =
                new StudioShipperService(
                        (project, sink) ->
                                new CompilerBuildGateway.CompilerBuildOutput(null, List.of()),
                        packer,
                        new ObjectMapper(),
                        executor);
        var result = service.prepareNow(project(), ignored -> {});
        var issue = result.issues().getFirst().toMap();
        assertEquals("PACKER_STRUCTURAL", issue.get("code"));
        assertEquals("studio-adapter", issue.get("codeOrigin"));
        var facts = (Map<?, ?>) issue.get("facts");
        assertEquals(true, facts.get("blocking"));
        assertEquals(42, facts.get("assetId"));
        assertEquals(root.resolve("evidence.json").toString(), facts.get("evidencePath"));
        assertEquals("not-recorded", facts.get("bankAvailability"));
        assertFalse(facts.containsKey("bankId"));
    }

    @Test
    void neutralCompilerFailureKeepsPayloadAndDoesNotRunPacker() {
        var value =
                new LinkedHashMap<>(
                        DiagnosticValues.issue("PBC_INVALID_IR", "ERROR", "invalid RET"));
        value.put("checkId", "compiler.verify.ret-stack-height");
        value.put("failureKind", "program-rejection");
        value.put("facts", Map.of("expectedHeight", 0, "actualHeight", 1));
        var issue = StudioDiagnostic.fromMap(value);
        var service =
                shipper(
                        (project, sink) -> {
                            throw new CompilerBuildFailure(
                                    "rejected",
                                    List.of(issue),
                                    Map.of("analysisId", "original"),
                                    true);
                        },
                        false);
        var result = service.prepareNow(project(), ignored -> {});
        assertEquals(issue.toMap(), result.issues().getFirst().toMap());
        assertEquals("original", result.context().get("analysisId"));
        assertEquals("rejected", result.summary().get("validationStatus"));
    }

    @Test
    void cancellationDuringCompileOrPackRemainsCancellation() throws Exception {
        Files.writeString(
                root.resolve("prometeu.json"),
                "{\"manifest_version\":2,\"app_id\":\"12345678-1234-4234-8234-1234deadbeef\",\"identity_sha256\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\"}");
        for (boolean duringPack : List.of(false, true)) {
            var result =
                    shipper(
                                    (project, sink) -> {
                                        if (!duringPack) throw new CancellationException();
                                        return new CompilerBuildGateway.CompilerBuildOutput(
                                                null, List.of());
                                    },
                                    duringPack)
                            .prepareNow(project(), ignored -> {});
            assertEquals(ShipperPreparationStatus.CANCELLED, result.status());
            assertEquals("cancelled", result.summary().get("validationStatus"));
            assertNull(result.manifestPath());
        }
    }
}
