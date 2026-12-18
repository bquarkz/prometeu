package p.studio.app.runtime;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.assets.*;
import p.studio.api.assets.AssetBudgets.*;
import p.studio.api.assets.AssetOperationStatus;
import p.studio.api.automation.*;
import p.studio.api.project.*;
import p.studio.app.assets.*;
import p.studio.app.compiler.InstalledCompilerGateway;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.app.packer.InstalledNativePacker;
import p.studio.core.assets.PackerAssetPacking;
import p.studio.core.shipper.StudioShipperService;

/** Real runtime-contract build/preflight and process execution. */
@Tag("integration")
class AssetManagedBuildInstalledRuntimeTest {
    @TempDir Path root;

    Map<String, String> files(Path directory) throws Exception {
        var result = new TreeMap<String, String>();
        try (var paths = Files.walk(directory)) {
            for (Path file : paths.filter(Files::isRegularFile).toList())
                result.put(
                        directory.relativize(file).toString(),
                        HexFormat.of()
                                .formatHex(
                                        MessageDigest.getInstance("SHA-256")
                                                .digest(Files.readAllBytes(file))));
        }
        return result;
    }

    @Test
    void bothPoolsRejectSeventeenthBeforePublicationThenReducedPreloadBuildRunsWithSameGuard()
            throws Exception {
        String install = System.getProperty("studio.test.runtimeInstall", "");
        assertFalse(install.isBlank());
        var setup = new ProjectLocalStudioSetup(install, null);
        var evidence = new ArrayList<Map<String, Object>>();
        for (String type : List.of("glyph", "scene"))
            try (var fixture = new SmallAssetProject(root.resolve(type));
                    var workers = Executors.newFixedThreadPool(2)) {
                var source = type.equals("scene") ? fixture.glyph("source", false) : null;
                for (int i = 0; i < 16; i++)
                    if (type.equals("glyph")) fixture.glyph("bank" + i, true);
                    else fixture.scene("bank" + i, source, true);
                var budgets =
                        new AssetBudgetInspection(
                                fixture.json, fixture.packer.workspaceService(), p -> setup);
                var snapshot = budgets.inspect(fixture.project);
                assertEquals(
                        QualificationState.declared,
                        snapshot.qualification().state(),
                        snapshot.qualification().reason());
                assertTrue(snapshot.managedExecutionAllowed(), snapshot.toString());
                var shipper =
                        new StudioShipperService(
                                        InstalledCompilerGateway.create(null),
                                        fixture.packer.workspaceService(),
                                        fixture.json,
                                        new ExecutorOperationExecutor(workers))
                                .withPackExecution(
                                        InstalledNativePacker.create(
                                                fixture.packer.workspaceService(), fixture.json))
                                .withManifestExecution(InstalledNativePacker.manifest())
                                .withAssetPreflight(budgets);
                var first =
                        shipper.prepare(fixture.project, event -> {})
                                .completion()
                                .toCompletableFuture()
                                .get(45, TimeUnit.SECONDS);
                assertTrue(first.success(), first.diagnostics().toString());
                var before = files(fixture.root.resolve("build"));
                var extra =
                        type.equals("glyph")
                                ? fixture.glyph("extra", true)
                                : fixture.scene("extra", source, true);
                var rejected =
                        shipper.prepare(fixture.project, event -> {})
                                .completion()
                                .toCompletableFuture()
                                .get(45, TimeUnit.SECONDS);
                assertFalse(rejected.success());
                assertTrue(
                        rejected.issues().stream()
                                .anyMatch(i ->
                                        "PRELOAD_CAPACITY_EXCEEDED".equals(i.toMap().get("code"))),
                        rejected.issues().toString());
                assertEquals(before, files(fixture.root.resolve("build")));
                var packed =
                        new PackerAssetPacking(
                                        fixture.packer.workspaceService(),
                                        new ExecutorOperationExecutor(workers))
                                .withAssetPreflight(budgets)
                                .pack(fixture.project)
                                .completion()
                                .toCompletableFuture()
                                .get(15, TimeUnit.SECONDS);
                assertEquals(AssetOperationStatus.FAILED, packed.status());
                assertTrue(
                        packed.diagnostics().stream()
                                .anyMatch(d -> "PRELOAD_CAPACITY_EXCEEDED".equals(d.code())));
                assertEquals(before, files(fixture.root.resolve("build")));
                var disabled =
                        fixture.commands.updateContract(
                                fixture.project,
                                extra,
                                false,
                                "NONE",
                                Map.of(),
                                type.equals("glyph")
                                        ? Map.of("tile_size", "16x16", "specialization", "tilemap")
                                        : Map.of());
                assertTrue(disabled.success(), disabled.errorMessage());
                var reduced = budgets.inspect(fixture.project);
                assertTrue(reduced.buildAllowed());
                assertTrue(reduced.pools().stream().anyMatch(Pool::potentialExceedsKnownLimit));
                var built =
                        shipper.prepare(fixture.project, event -> {})
                                .completion()
                                .toCompletableFuture()
                                .get(45, TimeUnit.SECONDS);
                assertTrue(built.success(), built.diagnostics().toString());
                var admitted =
                        new ManagedAssetGuard(fixture.json)
                                .require(fixture.root, built.manifestPath().getParent(), setup);
                var session =
                        new HeadlessProcessGateway(fixture.json, p -> setup)
                                .boot(fixture.project, "qualified-" + type, built);
                try {
                    var frame = session.advance(1, p -> {});
                    assertEquals(AutomationOutcome.Kind.SUCCEEDED, frame.kind());
                    assertEquals(1, frame.completedFrames());
                } finally {
                    session.shutdown().toCompletableFuture().get(7, TimeUnit.SECONDS);
                }
                Path program = built.manifestPath().getParent().resolve("program.pbx");
                byte[] originalProgram = Files.readAllBytes(program);
                Files.writeString(program, "changed", StandardOpenOption.APPEND);
                assertEquals(
                        "ASSET_BUILD_BYTES_CHANGED",
                        assertThrows(
                                        AutomationException.class,
                                        () ->
                                                new ManagedAssetGuard(fixture.json)
                                                        .require(
                                                                fixture.root,
                                                                built.manifestPath().getParent(),
                                                                setup))
                                .failure()
                                .details()
                                .get("code"));
                Files.write(program, originalProgram);
                Files.writeString(
                        fixture.root.resolve("assets/bank0/asset.json"),
                        "\n",
                        StandardOpenOption.APPEND);
                assertEquals(
                        "ASSET_BUILD_INPUTS_CHANGED",
                        assertThrows(
                                        AutomationException.class,
                                        () ->
                                                new ManagedAssetGuard(fixture.json)
                                                        .require(
                                                                fixture.root,
                                                                built.manifestPath().getParent(),
                                                                setup))
                                .failure()
                                .details()
                                .get("code"));
                evidence.add(
                        Map.of(
                                "bankType",
                                type,
                                "initialBudget",
                                snapshot,
                                "rejectedBuild",
                                rejected.diagnosticView(),
                                "previousOutputPreserved",
                                true,
                                "reducedBudget",
                                reduced,
                                "admission",
                                admitted));
            }
        Path output = Path.of("build/asset-authoring-qualification");
        Files.createDirectories(output);
        new ObjectMapper()
                .writerWithDefaultPrettyPrinter()
                .writeValue(output.resolve("managed-boundaries.json").toFile(), evidence);
    }

    @Test
    void unrecordedBuildAndIncompatibleRuntimeVersionCannotStartManagedExecution()
            throws Exception {
        Path install = Path.of(System.getProperty("studio.test.runtimeInstall", "")).toRealPath();
        var setup = new ProjectLocalStudioSetup(install.toString(), null);
        try (var fixture = new SmallAssetProject(root.resolve("unknown"))) {
            fixture.glyph("bank", true);
            var unqualified = fixture.build();
            assertTrue(unqualified.success());
            var failure =
                    assertThrows(
                            AutomationException.class,
                            () ->
                                    new ManagedAssetGuard(fixture.json)
                                            .require(
                                                    fixture.root,
                                                    unqualified.manifestPath().getParent(),
                                                    setup));
            assertEquals(AutomationFailure.Code.RUNTIME_INCOMPATIBLE, failure.failure().code());
            Path changed = Files.createDirectories(root.resolve("changed-installation"));
            for (String name : List.of("prometeu", "prometeu-headless", "prometeu-runtime"))
                Files.copy(
                        install.resolve(name),
                        changed.resolve(name),
                        StandardCopyOption.COPY_ATTRIBUTES);
            Path headless = changed.resolve("prometeu-headless");
            Files.writeString(
                    headless,
                    "#!/bin/sh\nprintf '%s\\n' 'prometeu-headless incompatible-test-version'\n");
            assertTrue(headless.toFile().setExecutable(true));
            var incompatible = new ProjectLocalStudioSetup(changed.toString(), null);
            var selected = new AssetCapacityProfiles(fixture.json).select(incompatible);
            assertEquals(QualificationState.unknown, selected.state());
            assertTrue(selected.reason().contains("version"), selected.reason());
            assertEquals(
                    AutomationFailure.Code.RUNTIME_INCOMPATIBLE,
                    assertThrows(
                                    AutomationException.class,
                                    () ->
                                            new ManagedAssetGuard(fixture.json)
                                                    .require(
                                                            fixture.root,
                                                            unqualified.manifestPath().getParent(),
                                                            incompatible))
                            .failure()
                            .code());
            assertEquals(
                    QualificationState.unknown,
                    new AssetCapacityProfiles(fixture.json)
                            .select(ProjectLocalStudioSetup.defaults())
                            .state());
        }
    }
}
