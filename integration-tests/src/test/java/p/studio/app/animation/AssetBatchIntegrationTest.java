package p.studio.app.animation;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.io.TempDir;
import p.animation.AnimationCodec;
import p.animation.AnimationValidator;
import p.packer.PackerWorkspaceService;
import p.studio.api.assets.*;
import p.studio.api.assets.AssetBatches.*;
import p.studio.api.assets.animation.AnimationService;
import p.studio.api.automation.*;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.app.assets.AssetBatchJson;
import p.studio.app.assets.AssetBudgetInspection;
import p.studio.app.assets.FileAssetBatchWorkspace;
import p.studio.app.mcp.LocalMcpServer;
import p.studio.app.mcp.McpAssetAuthoringTools;
import p.studio.app.mcp.McpToolCatalog;
import p.studio.app.mcp.McpToolRegistry;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.core.assets.DefaultAssetAuthoringService;
import p.studio.core.project.*;
import p.studio.core.session.DefaultAutomationSession;

/** Real packer/filesystem composition behind the same human/task service. */
@Tag("integration")
class AssetBatchIntegrationTest {
    @TempDir Path root;
    AnimationIntegrationFixture fixture;
    FileAssetBatchWorkspace disk;
    AssetAuthoringService service;
    ExecutorService workers;
    DefaultAutomationSession session;
    final AssetReference hero = AssetReference.forAssetId(1);

    @BeforeEach
    void open() throws Exception {
        fixture = new AnimationIntegrationFixture();
        fixture.root = root;
        fixture.setup();
        root = fixture.root;
        workers = Executors.newFixedThreadPool(4);
        var operations = new ExecutorOperationExecutor(workers);
        session = new DefaultAutomationSession(root, operations);
        var projects = new ProjectAccessRegistry();
        projects.register(root, session::enterManual, () -> true, session);
        disk =
                new FileAssetBatchWorkspace(
                        fixture.mapper,
                        fixture.packer.workspaceService(),
                        new AssetBudgetInspection(
                                        fixture.mapper,
                                        fixture.packer.workspaceService(),
                                        p -> new ProjectLocalStudioSetup(null, null))
                                ::inspect);
        var catalog =
                new ProjectCatalogService(
                        root.getParent(),
                        fixture.mapper,
                        new ProjectLocalStudioSetupStore(fixture.mapper));
        service = new DefaultAssetAuthoringService(projects, catalog, disk, operations);
    }

    @AfterEach
    void close() {
        try {
            if (session != null) session.closeAsync().toCompletableFuture().join();
        } finally {
            if (workers != null) workers.shutdownNow();
            if (fixture != null) fixture.close();
        }
    }

    Request request(List<Mutation> changes, List<Rebind> rebinds) {
        return new Request(service.revision(root, null), changes, rebinds, List.of());
    }

    String hash(Path path) throws Exception {
        return HexFormat.of()
                .formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
    }

    @Test
    void identicalReimportIsNoOpAndDurableCommitQueriesSurviveAReopenedAdapter() throws Exception {
        fixture.manual.execute(
                AnimationService.Request.save(
                        fixture.project, fixture.uuid, null, fixture.document()));
        byte[] source = Files.readAllBytes(fixture.bankRoot.resolve("asset.json")),
                animation = Files.readAllBytes(fixture.bankRoot.resolve("animations.studio.json"));
        var input =
                new PngInput("assets/hero/g0.png", null, hash(fixture.bankRoot.resolve("g0.png")));
        var request = request(List.of(new ImportPng("same", input, hero, "g0.png")), List.of());
        var preview = service.preview(root, null, "same", request);
        assertEquals(PreviewState.no_op, preview.state(), preview.toString());
        assertEquals(preview, service.preview(root, null, "same", request));
        var result = service.commit(root, null, "commit", preview.batchId(), preview.revision());
        assertEquals(CommitState.no_op, result.state());
        assertEquals(
                result,
                service.commit(root, null, "commit", preview.batchId(), preview.revision()));
        assertArrayEquals(source, Files.readAllBytes(fixture.bankRoot.resolve("asset.json")));
        assertArrayEquals(
                animation, Files.readAllBytes(fixture.bankRoot.resolve("animations.studio.json")));
        var reopened =
                new FileAssetBatchWorkspace(
                        fixture.mapper,
                        fixture.packer.workspaceService(),
                        p -> {
                            throw new UnsupportedOperationException();
                        });
        assertEquals(result, reopened.result(fixture.project, null, preview.batchId()));
    }

    @Test
    void reorderRequiresEveryExplicitReferenceAndThenPublishesItsAnimationBindings()
            throws Exception {
        fixture.manual.execute(
                AnimationService.Request.save(
                        fixture.project, fixture.uuid, null, fixture.document()));
        byte[] original = Files.readAllBytes(fixture.bankRoot.resolve("asset.json"));
        var changes =
                List.<Mutation>of(
                        new ComposeBank("order", hero, List.of("g2.png", "g1.png", "g0.png")));
        var rejected = service.preview(root, null, "reject-order", request(changes, List.of()));
        assertEquals(PreviewState.rejected, rejected.state());
        assertFalse(rejected.affectedReferences().isEmpty());
        assertArrayEquals(original, Files.readAllBytes(fixture.bankRoot.resolve("asset.json")));
        var mappings = new ArrayList<Rebind>();
        var groups = new HashMap<Artifact, List<ReferenceUse>>();
        rejected.affectedReferences()
                .forEach(reference ->
                        groups.computeIfAbsent(reference.target(), key -> new ArrayList<>())
                                .add(reference));
        groups.forEach((from, uses) -> mappings.add(new Rebind(from, from, uses)));
        var accepted = service.preview(root, null, "rebind-order", request(changes, mappings));
        assertEquals(PreviewState.ready, accepted.state(), accepted.toString());
        var result =
                service.commit(
                        root, null, "publish-order", accepted.batchId(), accepted.revision());
        assertTrue(result.applied());
        var document =
                new AnimationCodec()
                        .decode(
                                Files.readString(
                                        fixture.bankRoot.resolve("animations.studio.json")));
        var bank = fixture.layouts.resolve(root, fixture.uuid);
        new AnimationValidator().requireValid(document, bank);
        assertEquals(
                2,
                document.bindings().stream()
                        .filter(b -> b.artifactId().equals("g0"))
                        .findFirst()
                        .orElseThrow()
                        .glyphId());
    }

    @Test
    void appendPreservesPublishedIdentitiesAndANewReplacementSurvivesAmendedPreview()
            throws Exception {
        fixture.manual.execute(
                AnimationService.Request.save(
                        fixture.project, fixture.uuid, null, fixture.document()));
        var original = service.artifacts(root, null, hero);
        byte[] animation = Files.readAllBytes(fixture.bankRoot.resolve("animations.studio.json"));
        var append =
                List.<Mutation>of(
                        new ImportPng(
                                "append",
                                new PngInput(
                                        "assets/hero/g0.png",
                                        null,
                                        hash(fixture.bankRoot.resolve("g0.png"))),
                                hero,
                                "g3.png"),
                        new ComposeBank(
                                "compose", hero, List.of("g0.png", "g1.png", "g2.png", "g3.png")));
        var preview = service.preview(root, null, "append", request(append, List.of()));
        assertTrue(preview.canCommit(), preview.toString());
        assertTrue(
                service.commit(root, null, "append-commit", preview.batchId(), preview.revision())
                        .applied());
        assertEquals(original, service.artifacts(root, null, hero).subList(0, 3));
        assertArrayEquals(
                animation, Files.readAllBytes(fixture.bankRoot.resolve("animations.studio.json")));
        // Propose a new artifact and replace an old referenced one in this same reviewed batch.
        var replace =
                List.<Mutation>of(
                        new ImportPng(
                                "new",
                                new PngInput(
                                        "assets/hero/g0.png",
                                        null,
                                        hash(fixture.bankRoot.resolve("g0.png"))),
                                hero,
                                "g4.png"),
                        new ComposeBank(
                                "replace", hero, List.of("g4.png", "g1.png", "g2.png", "g3.png")));
        var rejected = service.preview(root, null, "replacement", request(replace, List.of()));
        assertEquals(PreviewState.rejected, rejected.state());
        var target =
                service.previewArtifacts(root, null, rejected.batchId(), hero).stream()
                        .filter(a -> a.sourcePath().endsWith("g4.png"))
                        .findFirst()
                        .orElseThrow()
                        .identity();
        var grouped = new LinkedHashMap<Artifact, List<ReferenceUse>>();
        rejected.affectedReferences()
                .forEach(use ->
                        grouped.computeIfAbsent(use.target(), ignored -> new ArrayList<>())
                                .add(use));
        var mappings =
                grouped.entrySet().stream()
                        .map(e ->
                                new Rebind(
                                        e.getKey(),
                                        e.getKey().artifactId().equals("g0") ? target : e.getKey(),
                                        e.getValue()))
                        .toList();
        var accepted =
                service.preview(root, null, "replacement-reviewed", request(replace, mappings));
        assertTrue(accepted.canCommit(), accepted.toString());
        assertTrue(
                service.commit(
                                root,
                                null,
                                "replacement-commit",
                                accepted.batchId(),
                                accepted.revision())
                        .applied());
        new AnimationValidator()
                .requireValid(
                        new AnimationCodec()
                                .decode(
                                        Files.readString(
                                                fixture.bankRoot.resolve(
                                                        "animations.studio.json"))),
                        fixture.layouts.resolve(root, fixture.uuid));
    }

    @Test
    void changedAuthorizedExternalPngIsRejectedBeforeCommit() throws Exception {
        Path external = Files.createTempFile("asset-source-", ".png");
        try {
            Files.copy(
                    fixture.bankRoot.resolve("g0.png"),
                    external,
                    StandardCopyOption.REPLACE_EXISTING);
            var grant = service.authorizePng(root, external);
            var preview =
                    service.preview(
                            root,
                            null,
                            "external",
                            request(
                                    List.of(
                                            new ImportPng(
                                                    "external",
                                                    new PngInput(
                                                            null, grant.grantId(), grant.sha256()),
                                                    hero,
                                                    "external.png")),
                                    List.of()));
            assertTrue(preview.canCommit(), preview.toString());
            Files.copy(
                    fixture.bankRoot.resolve("g1.png"),
                    external,
                    StandardCopyOption.REPLACE_EXISTING);
            var result =
                    service.commit(
                            root, null, "external-commit", preview.batchId(), preview.revision());
            assertEquals(CommitState.rejected, result.state());
            assertTrue(
                    result.diagnostics().stream()
                            .anyMatch(d -> d.code().equals("PNG_SOURCE_CHANGED")));
            assertFalse(Files.exists(fixture.bankRoot.resolve("external.png")));
        } finally {
            Files.deleteIfExists(external);
        }
    }

    @Test
    void externalChangeDuringPreviewStillConflictsWithReusedInputSnapshot() throws Exception {
        Files.writeString(root.resolve("src/main.pbs"), "[Frame] fn frame() -> void {}\n");
        var changed = new AtomicBoolean();
        var delegate = fixture.packer.workspaceService();
        var observed =
                (PackerWorkspaceService)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {PackerWorkspaceService.class},
                                (proxy, method, args) -> {
                                    if (method.getName().equals("validatePackWorkspace")
                                            && changed.compareAndSet(false, true)) {
                                        var path = root.resolve("src/main.pbs");
                                        Files.writeString(
                                                path,
                                                Files.readString(path) + "\n// external update\n");
                                    }
                                    try {
                                        return method.invoke(delegate, args);
                                    } catch (InvocationTargetException failure) {
                                        throw failure.getCause();
                                    }
                                });
        var workspace =
                new FileAssetBatchWorkspace(
                        fixture.mapper,
                        observed,
                        p -> {
                            throw new UnsupportedOperationException();
                        });
        var before = Files.readAllBytes(fixture.bankRoot.resolve("asset.json"));
        var revision = workspace.revision(fixture.project);
        var request =
                new Request(
                        revision,
                        List.of(
                                new UpdateContract(
                                        "preload",
                                        hero,
                                        true,
                                        "NONE",
                                        Map.of(),
                                        Map.of("tile_size", "16x16"))),
                        List.of(),
                        List.of());
        var preview = workspace.preview(fixture.project, null, "external-during-preview", request);
        assertTrue(changed.get());
        assertEquals(PreviewState.conflict, preview.state());
        assertTrue(preview.conflicts().stream().anyMatch(c -> c.path().equals("src/main.pbs")));
        assertArrayEquals(before, Files.readAllBytes(fixture.bankRoot.resolve("asset.json")));
    }

    @Test
    void staleRevisionAndChangedPngRefuseBeforePublication() throws Exception {
        var preview =
                service.preview(
                        root,
                        null,
                        "preload",
                        request(
                                List.of(
                                        new UpdateContract(
                                                "preload",
                                                hero,
                                                true,
                                                "NONE",
                                                Map.of(),
                                                Map.of("tile_size", "16x16"))),
                                List.of()));
        assertTrue(preview.canCommit(), preview.toString());
        Files.writeString(
                root.resolve("prometeu.json"),
                Files.readString(root.resolve("prometeu.json")) + "\n");
        byte[] before = Files.readAllBytes(fixture.bankRoot.resolve("asset.json"));
        var result = service.commit(root, null, "stale", preview.batchId(), preview.revision());
        assertEquals(CommitState.conflict, result.state());
        assertFalse(result.conflicts().isEmpty());
        assertArrayEquals(before, Files.readAllBytes(fixture.bankRoot.resolve("asset.json")));
    }

    @Test
    void authenticatedHttpToolsPublishGlyphSceneAndOwnershipThroughTheSharedService()
            throws Exception {
        var json = AssetBatchJson.mapper(fixture.mapper);
        var registry =
                new McpToolRegistry(
                        new McpToolCatalog(json),
                        json,
                        McpAssetAuthoringTools.handlers(service, json));
        try (var server = new LocalMcpServer(json, registry);
                var http = HttpClient.newHttpClient()) {
            server.start();
            var credential = server.credentials().prepare(root.toRealPath());
            credential.activate();
            assertTrue(session.grant(false).toCompletableFuture().get().success());
            String task = session.acquire().task().value();
            class Client {
                String connection;
                int sequence;

                JsonNode post(String method, Object params) throws Exception {
                    var message =
                            json.createObjectNode()
                                    .put("jsonrpc", "2.0")
                                    .put("id", ++sequence)
                                    .put("method", method);
                    message.set("params", json.valueToTree(params));
                    if (method.startsWith("notifications/")) message.remove("id");
                    var request =
                            HttpRequest.newBuilder(server.connection().endpoint())
                                    .timeout(Duration.ofSeconds(20))
                                    .header("Content-Type", "application/json")
                                    .header("Accept", "application/json, text/event-stream")
                                    .header("Authorization", "Bearer " + credential.secret())
                                    .header(
                                            "MCP-Protocol-Version",
                                            LocalMcpServer.PROTOCOL_VERSION);
                    if (connection != null) request.header("Mcp-Session-Id", connection);
                    var response =
                            http.send(
                                    request.POST(
                                                    HttpRequest.BodyPublishers.ofString(
                                                            json.writeValueAsString(message)))
                                            .build(),
                                    HttpResponse.BodyHandlers.ofString());
                    if (method.startsWith("notifications/")) {
                        assertEquals(202, response.statusCode());
                        return json.nullNode();
                    }
                    assertEquals(200, response.statusCode(), response.body());
                    response.headers()
                            .firstValue("Mcp-Session-Id")
                            .ifPresent(value -> connection = value);
                    return json.readTree(response.body());
                }

                JsonNode call(String name, Map<String, Object> args) throws Exception {
                    var scoped = new LinkedHashMap<String, Object>(args);
                    scoped.put("projectRoot", root.toString());
                    scoped.put("taskId", task);
                    var response = post("tools/call", Map.of("name", name, "arguments", scoped));
                    if (response.has("error")) registry.call(name, json.valueToTree(scoped));
                    assertFalse(response.has("error"), response.toString());
                    var result = response.path("result");
                    assertFalse(result.path("isError").asBoolean(), result.toString());
                    return result.path("structuredContent").path("value");
                }

                Result publish(List<Mutation> mutations, List<Ownership> ownership)
                        throws Exception {
                    var revision =
                            json.treeToValue(
                                    call("studio_assets_revision", Map.of()).path("revision"),
                                    Revision.class);
                    var request = new Request(revision, mutations, List.of(), ownership);
                    String requestId = UUID.randomUUID().toString();
                    var value =
                            call(
                                    "studio_assets_preview",
                                    Map.of("clientRequestId", requestId, "request", request));
                    var preview = json.treeToValue(value, Preview.class);
                    assertTrue(preview.canCommit(), value.toString());
                    assertEquals(
                            value,
                            call(
                                    "studio_assets_preview",
                                    Map.of("clientRequestId", requestId, "request", request)));
                    var committed =
                            call(
                                    "studio_assets_commit",
                                    Map.of(
                                            "clientRequestId",
                                            UUID.randomUUID().toString(),
                                            "batchId",
                                            preview.batchId(),
                                            "expectedRevision",
                                            revision));
                    var result = json.treeToValue(committed, Result.class);
                    assertTrue(result.applied(), committed.toString());
                    assertEquals(
                            committed,
                            call("studio_assets_result", Map.of("batchId", preview.batchId())));
                    return result;
                }
            }
            var client = new Client();
            client.post(
                    "initialize",
                    Map.of(
                            "protocolVersion",
                            LocalMcpServer.PROTOCOL_VERSION,
                            "clientInfo",
                            Map.of("name", "asset-qualification", "version", "1"),
                            "capabilities",
                            Map.of()));
            client.post("notifications/initialized", Map.of());
            var bank = AssetReference.forRelativeAssetRoot("shared");
            var scene = AssetReference.forRelativeAssetRoot("shared-scene");
            client.publish(
                    List.of(
                            new CreateBank(
                                    "create",
                                    "shared",
                                    "shared",
                                    AssetFamily.GLYPH_BANK,
                                    "GLYPH_INDEXED_V1",
                                    "NONE",
                                    true),
                            new UpdateContract(
                                    "tile",
                                    bank,
                                    true,
                                    "NONE",
                                    Map.of(),
                                    Map.of("tile_size", "16x16", "specialization", "tilemap")),
                            new ImportPng(
                                    "png",
                                    new PngInput(
                                            "assets/hero/g0.png",
                                            null,
                                            hash(fixture.bankRoot.resolve("g0.png"))),
                                    bank,
                                    "red.png"),
                            new ComposePalettes(
                                    "palette", bank, List.of(new Palette(0, List.of(0xff0000ffL)))),
                            new ComposeBank("compose", bank, List.of("red.png"))),
                    List.of());
            var artifact = service.artifacts(root, task, bank).getFirst();
            assertFalse(
                    client.call("studio_assets_artifacts", Map.of("assetReference", bank.value()))
                            .path("artifacts")
                            .isEmpty());
            var layers = new ArrayList<SceneLayer>();
            layers.add(
                    new SceneLayer(
                            true,
                            bank,
                            16,
                            1,
                            1,
                            1,
                            1,
                            List.of(new SceneTile(true, artifact.identity(), 0, false, false))));
            for (int i = 1; i < 4; i++)
                layers.add(
                        new SceneLayer(
                                false,
                                null,
                                0,
                                1,
                                1,
                                1,
                                1,
                                List.of(new SceneTile(false, null, 0, false, false))));
            client.publish(
                    List.of(
                            new CreateBank(
                                    "scene",
                                    "shared-scene",
                                    "shared-scene",
                                    AssetFamily.SCENE_BANK,
                                    "SCENE_TILED_V1",
                                    "NONE",
                                    true),
                            new ComposeTilemap("map", scene, layers)),
                    List.of());
            var source =
                    new PngInput(
                            "assets/hero/g0.png", null, hash(fixture.bankRoot.resolve("g0.png")));
            assertEquals(
                    CommitState.no_op,
                    client.publish(
                                    List.of(new ImportPng("same", source, bank, "red.png")),
                                    List.of())
                            .state());
            client.publish(
                    List.of(),
                    List.of(
                            new Ownership(
                                    bank,
                                    "assets/shared/red.png",
                                    "selected PNG",
                                    List.of(hero),
                                    false)));
            assertEquals(
                    1,
                    client.call(
                                    "studio_assets_dependencies",
                                    Map.of("assetReference", bank.value()))
                            .path("ownership")
                            .size());
            var budget = client.call("studio_assets_budget", Map.of());
            assertEquals("unknown", budget.path("qualification").path("state").asText());
            assertEquals(
                    service.budget(root, null).revision().sha256(),
                    budget.path("revision").path("sha256").asText());
            var manifest =
                    (ObjectNode)
                            fixture.mapper.readTree(
                                    fixture.bankRoot.resolve("asset.json").toFile());
            ((ObjectNode) manifest.path("artifacts").get(1)).put("index", 3);
            fixture.mapper.writeValue(fixture.bankRoot.resolve("asset.json").toFile(), manifest);
            var diagnostics = client.call("studio_assets_budget", Map.of()).path("diagnostics");
            assertTrue(
                    diagnostics.toString().contains("GLYPH_INDICES_NONCONTIGUOUS"),
                    diagnostics.toString());
            assertTrue(diagnostics.toString().contains("missingIndices"));
        }
    }

    @Test
    void currentTaskAuthorityPrecedesDedupAndHumanMutationsAreBlockedDuringGrant()
            throws Exception {
        assertTrue(session.grant(false).toCompletableFuture().get(5, TimeUnit.SECONDS).success());
        String task = session.acquire().task().value();
        var request = request(List.of(), List.of());
        var preview = service.preview(root, task, "task-preview", request);
        assertEquals(preview, service.preview(root, task, "task-preview", request));
        assertThrows(
                ControlDeniedException.class, () -> service.preview(root, null, "human", request));
        var different =
                new Request(
                        request.expectedRevision(),
                        List.of(new BuildParticipation("exclude", hero, false)),
                        List.of(),
                        List.of());
        assertEquals(
                AutomationFailure.Code.CLIENT_REQUEST_CONFLICT,
                assertThrows(
                                AutomationException.class,
                                () -> service.preview(root, task, "task-preview", different))
                        .failure()
                        .code());
        session.reclaim().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertThrows(
                ControlDeniedException.class,
                () -> service.preview(root, task, "task-preview", request));
        assertEquals(preview, service.preview(root, null, preview.batchId()));
    }
}
