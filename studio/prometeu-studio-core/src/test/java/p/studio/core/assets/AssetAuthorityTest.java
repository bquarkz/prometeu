package p.studio.core.assets;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.packer.PackerWorkspaceService;
import p.packer.dtos.PackerPackExecutionSummaryDTO;
import p.packer.messages.PackWorkspaceResult;
import p.packer.messages.PackerOperationStatus;
import p.studio.api.assets.*;
import p.studio.api.assets.metadata.AssetStudioGlyphSpecialization;
import p.studio.api.automation.*;
import p.studio.api.project.*;
import p.studio.core.assets.metadata.AssetStudioMetadataService;
import p.studio.core.project.ProjectAccessRegistry;
import p.studio.core.session.DefaultAutomationSession;
import p.studio.core.shipper.StudioShipperService;
import p.studio.core.support.ControlledOperations;

class AssetAuthorityTest {
    @TempDir Path root;

    @Test
    void manualPackUsesConfiguredExecutionAndProjectRuntime() {
        var project = new ProjectReference("Test", "1", "pbs", 1, ProjectTarget.Game, root);
        var setup = new ProjectLocalStudioSetup("/configured/runtime", null);
        var packer =
                (PackerWorkspaceService)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class[] {PackerWorkspaceService.class},
                                (proxy, method, args) -> {
                                    throw new AssertionError("Legacy pack execution: " + method);
                                });
        var operations = new ControlledOperations();
        var packing =
                new PackerAssetPacking(packer, operations)
                        .withPackExecution(
                                (request, actualSetup) -> {
                                    assertEquals(root, request.project().rootPath());
                                    assertEquals(setup, actualSetup);
                                    assertEquals(
                                            SoundBanks.MAX_DECODED_BYTES,
                                            request.soundDecodedByteLimit());
                                    return new PackWorkspaceResult(
                                            PackerOperationStatus.SUCCESS,
                                            "packed",
                                            new PackerPackExecutionSummaryDTO(
                                                    "assets.pa", 0, 0, List.of()));
                                },
                                ignored -> setup);
        var operation = packing.pack(project);
        operations.last.finish();
        assertEquals(
                AssetOperationStatus.SUCCESS,
                operation.completion().toCompletableFuture().join().status());
    }

    @Test
    void actualMutatorsRejectDirectCallsButInspectionRemainsAvailable() {
        var access = new ProjectAccessRegistry();
        var automation = new DefaultAutomationSession(root, new ControlledOperations());
        access.register(root, automation::enterManual);
        var project = new ProjectReference("Test", "1", "pbs", 1, ProjectTarget.Game, root);
        var packer =
                (PackerWorkspaceService)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class[] {PackerWorkspaceService.class},
                                (proxy, method, args) -> {
                                    throw new AssertionError(
                                            "Rejected call reached packer: " + method);
                                });
        var commands = new PackerAssetCommands(packer, access);
        var packing = new PackerAssetPacking(packer, new ControlledOperations(), access);
        var shipper =
                new StudioShipperService(
                        (p, log) -> {
                            throw new AssertionError("must not compile");
                        },
                        packer,
                        new ObjectMapper(),
                        new ControlledOperations(),
                        access);
        var storage = new FileSystemAssetWorkspaceStorage(access);
        var metadata = new AssetStudioMetadataService(new ObjectMapper(), access);
        automation.grant(false).toCompletableFuture().join();
        for (int state = 0; state < 2; state++) {
            assertThrows(
                    ControlDeniedException.class,
                    () -> commands.delete(project, AssetReference.of("test")));
            assertThrows(
                    ControlDeniedException.class,
                    () -> commands.register(project, AssetReference.of("test")));
            assertThrows(ControlDeniedException.class, () -> storage.prepare(project));
            assertThrows(ControlDeniedException.class, () -> packing.pack(project));
            assertThrows(ControlDeniedException.class, () -> packing.deepSync(project));
            assertThrows(ControlDeniedException.class, () -> shipper.prepare(project, log -> {}));
            assertThrows(
                    ControlDeniedException.class,
                    () ->
                            metadata.writeGlyphSpecialization(
                                    root, AssetStudioGlyphSpecialization.NONE));
            assertFalse(storage.assetManifestExists(project, "missing"));
            assertNotNull(metadata.read(root, AssetFamily.GLYPH_BANK));
            automation.acquire();
        }
        assertFalse(Files.exists(root.resolve("assets")));
        automation.reclaim().toCompletableFuture().join();
        assertTrue(storage.prepare(project).success());
    }
}
