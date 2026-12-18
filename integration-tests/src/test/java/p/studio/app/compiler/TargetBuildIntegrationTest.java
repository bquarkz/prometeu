package p.studio.app.compiler;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.*;
import java.util.*;
import java.util.HexFormat;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import p.packer.PackerWorkspaceService;
import p.studio.AppMode;
import p.studio.api.automation.*;
import p.studio.api.operation.OperationExecutor;
import p.studio.api.project.ProjectCatalog;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.project.ProjectReference;
import p.studio.api.session.*;
import p.studio.api.shipper.Shipper;
import p.studio.api.shipper.ShipperPrepareResult;
import p.studio.app.StudioApplicationConfiguration;
import p.studio.app.packer.InstalledNativePacker;
import p.studio.compiler.FrontendRegistryService;
import p.studio.core.assets.PackExecution;
import p.studio.core.project.ProjectLocalStudioSetupStore;
import p.studio.core.shipper.CompilerBuildGateway;
import p.studio.core.shipper.StudioShipperService;
import p.studio.identity.TitleIdentity;

/** Real compiler/packer/project composition using the configured runtime installation. */
@Tag("integration")
class TargetBuildIntegrationTest {
    @TempDir Path root;
    ConfigurableApplicationContext app;
    ProjectSession project;
    TaskTools tools;
    String task;
    ObjectMapper mapper;

    @BeforeEach
    void open() throws Exception {
        root = root.toRealPath();
        Files.createDirectories(root.resolve("src"));
        Files.createDirectories(root.resolve("tests/life"));
        Files.createDirectories(root.resolve("tests/shop"));
        Files.writeString(root.resolve("src/main.pbs"), "[Frame] fn frame() -> void {}\n");
        Files.writeString(root.resolve("src/mod.barrel"), "pub fn frame() -> void;\n");
        Files.writeString(root.resolve("tests/life/main.pbs"), "[Frame] fn frame() -> void {}\n");
        Files.writeString(root.resolve("tests/shop/main.pbs"), "[Frame] fn frame() -> void {}\n");
        Files.writeString(
                root.resolve("prometeu.json"),
                """
                {"name":"targetfixture","version":"1.0.0","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[],
                 "testTargets":{"schemaVersion":1,"targets":[
                  {"id":"life","entrypoint":"tests/life/main.pbs","sourceRoots":["src","tests/life"],"supportRoots":[],"exclusions":["src/main.pbs"],"cases":["health"],"logTag":41000},
                  {"id":"shop-save","entrypoint":"tests/shop/main.pbs","sourceRoots":["src","tests/shop"],"supportRoots":[],"exclusions":["src/main.pbs"],"cases":["save"],"logTag":41001}]}}
                """);
        app =
                new SpringApplicationBuilder(StudioApplicationConfiguration.class)
                        .web(WebApplicationType.NONE)
                        .headless(true)
                        .run();
        mapper = app.getBean(ObjectMapper.class);
        project =
                app.getBean(ProjectSessionFactory.class)
                        .open(app.getBean(ProjectCatalog.class).openProject(root));
        configureRuntime();
        tools = app.getBean(TaskTools.class);
        project.automation().grant(false).toCompletableFuture().get(5, TimeUnit.SECONDS);
        task = tools.acquire(root).task().value();
    }

    void configureRuntime() {
        String installation = System.getProperty("studio.test.runtimeInstall", "");
        if (installation.isBlank())
            throw new IllegalStateException("studio.test.runtimeInstall is required");
        app.getBean(ProjectLocalStudioSetupStore.class)
                .save(project.projectReference(), new ProjectLocalStudioSetup(installation, null));
    }

    @AfterEach
    void close() {
        try {
            if (project != null) project.close();
        } finally {
            if (app != null) app.close();
        }
    }

    TrackedOperation build(String request, String target) throws Exception {
        tools.build(root, task, request, target);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        do {
            var operation = tools.operation(root, task, new OperationLookup(null, request));
            if (operation.workerTerminated()) return operation;
            Thread.sleep(5);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Target build worker did not terminate");
    }

    @Test
    void immutableTargetArtifactsProvenanceDedupAndManualProductionBuildAreIndependent()
            throws Exception {
        byte[] projectManifest = Files.readAllBytes(root.resolve("prometeu.json"));
        byte[] production = Files.readAllBytes(root.resolve("src/main.pbs"));
        var first = build("life-build", "life");
        assertNotNull(first.buildResult());
        assertTrue(first.buildResult().success(), first.buildResult().diagnostics().toString());
        assertNotNull(first.buildId());
        Path firstRoot = root.resolve(".studio/test-builds/life").resolve(first.buildId());
        assertEquals(firstRoot.resolve("manifest.json"), first.buildResult().manifestPath());
        assertFalse(Files.exists(root.resolve("build/manifest.json")));
        assertPackagedIdentity(firstRoot.resolve("manifest.json"));
        byte[] originalPbx = Files.readAllBytes(firstRoot.resolve("program.pbx"));
        byte[] originalManifest = Files.readAllBytes(firstRoot.resolve("manifest.json"));
        var provenance = mapper.readTree(firstRoot.resolve("build-provenance.json").toFile());
        assertEquals("life", provenance.path("targetId").asText());
        assertEquals(first.buildId(), provenance.path("buildId").asText());
        assertTrue(provenance.path("sources").has(root.resolve("tests/life/main.pbs").toString()));
        assertFalse(provenance.path("sources").has(root.resolve("src/main.pbs").toString()));
        assertTrue(
                provenance
                        .path("dependencyConfigurationSha256")
                        .has(root.resolve("prometeu.json").toString()));
        assertEquals(64, provenance.path("revision").asText().length());
        var duplicate = tools.build(root, task, "life-build", "life");
        assertEquals(first.operation().id(), duplicate.operation().id());
        assertEquals(
                AutomationFailure.Code.CLIENT_REQUEST_CONFLICT,
                assertThrows(
                                AutomationException.class,
                                () -> tools.build(root, task, "life-build", "shop-save"))
                        .failure()
                        .code());
        var second = build("shop-build", "shop-save");
        assertTrue(second.buildResult().success(), second.buildResult().diagnostics().toString());
        assertNotEquals(first.buildId(), second.buildId());
        assertPackagedIdentity(second.buildResult().manifestPath());
        assertArrayEquals(originalPbx, Files.readAllBytes(firstRoot.resolve("program.pbx")));
        assertArrayEquals(originalManifest, Files.readAllBytes(firstRoot.resolve("manifest.json")));
        assertEquals(
                first.buildId(),
                tools.operation(root, task, new OperationLookup(null, "life-build")).buildId());
        tools.release(root, task).toCompletableFuture().get(10, TimeUnit.SECONDS);
        var manual =
                app.getBean(Shipper.class)
                        .prepare(project.projectReference(), ignored -> {})
                        .completion()
                        .toCompletableFuture()
                        .get(30, TimeUnit.SECONDS);
        assertTrue(manual.success(), manual.diagnostics().toString());
        assertEquals(root.resolve("build/manifest.json"), manual.manifestPath());
        assertEquals("production", manual.context().get("targetId"));
        assertPackagedIdentity(manual.manifestPath());
        var repeated =
                app.getBean(Shipper.class)
                        .prepare(project.projectReference(), ignored -> {})
                        .completion()
                        .toCompletableFuture()
                        .get(30, TimeUnit.SECONDS);
        assertTrue(repeated.success(), repeated.diagnostics().toString());
        assertPackagedIdentity(repeated.manifestPath());
        assertArrayEquals(projectManifest, Files.readAllBytes(root.resolve("prometeu.json")));
        assertArrayEquals(production, Files.readAllBytes(root.resolve("src/main.pbs")));
        assertArrayEquals(originalPbx, Files.readAllBytes(firstRoot.resolve("program.pbx")));
    }

    @Test
    void invalidSelectedSourceCannotPublishATestCartridgeOrUsableBuildIdentity() throws Exception {
        byte[] source = Files.readAllBytes(root.resolve("src/main.pbs"));
        Files.writeString(root.resolve("tests/life/bad.pbs"), "fn broken( this is invalid\n");
        var result = build("bad-test", "life");
        assertNull(result.buildId());
        assertNotNull(result.buildResult());
        assertFalse(result.buildResult().success());
        assertNull(result.buildResult().manifestPath());
        assertTrue(
                result.buildResult().issues().stream()
                        .anyMatch(issue ->
                                String.valueOf(issue.toMap().get("origin"))
                                        .contains("tests/life/bad.pbs")),
                result.buildResult().issues().toString());
        try (var files = Files.walk(root.resolve(".studio/test-builds/life"))) {
            assertTrue(files.noneMatch(p -> p.getFileName().toString().equals("manifest.json")));
        }
        assertArrayEquals(source, Files.readAllBytes(root.resolve("src/main.pbs")));
        var production = build("production-after-rejection", null);
        assertTrue(
                production.buildResult().success(),
                production.buildResult().diagnostics().toString());
    }

    @Test
    void cancellationWaitsForCleanupAndSourceRevisionChangesRefusePublication() throws Exception {
        var before = build("retained", "shop-save");
        assertTrue(before.buildResult().success(), before.buildResult().diagnostics().toString());
        byte[] manifest = Files.readAllBytes(before.buildResult().manifestPath());
        var entered = new CountDownLatch(1);
        var staged = new AtomicReference<Path>();
        var paused =
                shipperAfterCompile((project, output) -> {
                    staged.set(output);
                    entered.countDown();
                    try {
                        new CountDownLatch(1).await();
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new CancellationException("Cancelled fixture after compile");
                    }
                });
        var candidate = new BuildSelection("life", UUID.randomUUID().toString());
        var operation =
                project.automation()
                        .submit(
                                project.automation().snapshot().task(),
                                "Test build cancellation",
                                () -> {
                                    paused.prepareNow(
                                            project.projectReference(), candidate, ignored -> {});
                                    return new AutomationOutcome(
                                            AutomationOutcome.Kind.CANCELLED,
                                            0,
                                            0,
                                            List.of(),
                                            null);
                                });
        assertTrue(entered.await(10, TimeUnit.SECONDS));
        assertTrue(Files.isRegularFile(staged.get().resolve("program.pbx")));
        operation.cancel();
        operation.termination().toCompletableFuture().get(10, TimeUnit.SECONDS);
        assertFalse(Files.exists(staged.get()));
        assertFalse(
                Files.exists(
                        root.resolve(".studio/test-builds/life").resolve(candidate.buildId())));
        assertArrayEquals(manifest, Files.readAllBytes(before.buildResult().manifestPath()));
        var changed =
                shipperAfterCompile((project, output) -> {
                    try {
                        Files.writeString(
                                root.resolve("tests/life/main.pbs"),
                                "[Frame] fn frame() -> void { let external: int = 1; }\n");
                    } catch (IOException failure) {
                        throw new UncheckedIOException(failure);
                    }
                });
        var changedSelection = new BuildSelection("life", UUID.randomUUID().toString());
        var result = new AtomicReference<ShipperPrepareResult>();
        var changeOperation =
                project.automation()
                        .submit(
                                project.automation().snapshot().task(),
                                "Changed source build",
                                () -> {
                                    result.set(
                                            changed.prepareNow(
                                                    project.projectReference(),
                                                    changedSelection,
                                                    ignored -> {}));
                                    return new AutomationOutcome(
                                            AutomationOutcome.Kind.SUCCEEDED,
                                            0,
                                            0,
                                            List.of(),
                                            null);
                                });
        changeOperation.completion().toCompletableFuture().get(10, TimeUnit.SECONDS);
        changeOperation.termination().toCompletableFuture().get(10, TimeUnit.SECONDS);
        assertFalse(result.get().success());
        assertTrue(
                result.get().diagnostics().stream()
                        .anyMatch(m -> m.contains("Consumed source changed")),
                result.get().diagnostics().toString());
        assertFalse(
                Files.exists(
                        root.resolve(".studio/test-builds/life")
                                .resolve(changedSelection.buildId())));
        assertArrayEquals(manifest, Files.readAllBytes(before.buildResult().manifestPath()));
    }

    @Test
    void packagedLifeExamplesCompileBothTargetsWithLogSupportAbsentFromProduction()
            throws Exception {
        project.close();
        Path copy = root.resolve("packaged-example");
        Files.createDirectories(copy);
        String prefix = "pbs:example:game:1:isolated-tests/";
        int files = 0;
        for (var reference :
                FrontendRegistryService.require("pbs")
                        .documentation()
                        .orElseThrow()
                        .references(1, AppMode.Game)) {
            if (!reference.id().startsWith(prefix)) continue;
            Path destination = copy.resolve(reference.id().substring(prefix.length()));
            Files.createDirectories(destination.getParent());
            Files.writeString(destination, reference.text());
            files++;
        }
        assertTrue(files >= 10, "Packaged isolated test example is missing");
        root = copy.toRealPath();
        project =
                app.getBean(ProjectSessionFactory.class)
                        .open(app.getBean(ProjectCatalog.class).openProject(root));
        configureRuntime();
        project.automation().grant(false).toCompletableFuture().get(5, TimeUnit.SECONDS);
        task = tools.acquire(root).task().value();
        byte[] barrel = Files.readAllBytes(root.resolve("src/mod.barrel"));
        for (String target : List.of("life", "life-fail", "production")) {
            var result = build("packaged-" + target, target);
            assertTrue(
                    result.buildResult().success(), result.buildResult().diagnostics().toString());
            var manifest = mapper.readTree(result.buildResult().manifestPath().toFile());
            boolean usesLog =
                    StreamSupport.stream(manifest.path("capabilities").spliterator(), false)
                            .anyMatch(v -> v.asText().equals("log"));
            assertEquals(!target.equals("production"), usesLog);
            assertPackagedIdentity(result.buildResult().manifestPath());
            assertArrayEquals(barrel, Files.readAllBytes(root.resolve("src/mod.barrel")));
        }
    }

    void assertPackagedIdentity(Path path) throws Exception {
        var source = mapper.readTree(root.resolve("prometeu.json").toFile());
        var cartridge = mapper.readTree(path.toFile());
        assertEquals(2, cartridge.path("cartridge_version").intValue());
        var expected =
                new TitleIdentity(
                        source.path("app_id").textValue(),
                        source.path("identity_sha256").textValue());
        var actual =
                new TitleIdentity(
                        cartridge.path("app_id").textValue(),
                        cartridge.path("identity_sha256").textValue());
        assertEquals(expected, actual);
        assertArrayEquals(
                HexFormat.of().parseHex(expected.appId().replace("-", "")),
                HexFormat.of().parseHex(actual.appId().replace("-", "")));
        assertArrayEquals(
                HexFormat.of().parseHex(expected.sha256()),
                HexFormat.of().parseHex(actual.sha256()));
    }

    StudioShipperService shipperAfterCompile(BiConsumer<ProjectReference, Path> after) {
        var actual = app.getBean(CompilerBuildGateway.class);
        var wrapped =
                new CompilerBuildGateway() {
                    public CompilerBuildOutput compile(
                            ProjectReference project, Consumer<String> sink) {
                        return actual.compile(project, sink);
                    }

                    public CompilerBuildOutput compile(
                            ProjectReference project,
                            BuildSelection selection,
                            Path output,
                            Consumer<String> sink,
                            boolean nativeScene,
                            ProjectLocalStudioSetup setup) {
                        var result =
                                actual.compile(
                                        project, selection, output, sink, nativeScene, setup);
                        after.accept(project, output);
                        return result;
                    }
                };
        return new StudioShipperService(
                        wrapped,
                        app.getBean(PackerWorkspaceService.class),
                        mapper,
                        app.getBean(OperationExecutor.class))
                .withPackExecution(app.getBean(PackExecution.class))
                .withManifestExecution(InstalledNativePacker.manifest())
                .withProjectSetup(app.getBean(ProjectLocalStudioSetupStore.class)::load);
    }
}
