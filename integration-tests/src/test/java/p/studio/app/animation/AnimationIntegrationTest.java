package p.studio.app.animation;

import static org.junit.jupiter.api.Assertions.*;
import static p.animation.AnimationDocument.*;

import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import p.animation.*;
import p.studio.api.assets.animation.*;
import p.studio.api.automation.*;
import p.studio.app.mcp.*;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.core.assets.PackerAssetCatalog;
import p.studio.core.assets.animation.*;
import p.studio.core.project.*;
import p.studio.core.session.*;

class AnimationIntegrationTest extends AnimationIntegrationFixture {
    @Test
    void storedAnimationReportsValidationThroughAssetCatalog() throws Exception {
        var empty =
                new AnimationDocument(
                        1,
                        uuid.toString(),
                        document().bindings(),
                        List.of(
                                new Animator(
                                        "hero",
                                        "idle",
                                        List.of(new Clip("idle", "loop", List.of())))));
        Files.writeString(
                bankRoot.resolve(AnimationDocument.FILE_NAME), new AnimationCodec().encode(empty));
        var asset =
                new PackerAssetCatalog(packer.workspaceService())
                        .list(project, false).stream()
                                .filter(item -> uuid.toString().equals(item.assetUuid()))
                                .findFirst()
                                .orElseThrow();
        assertTrue(
                manual.getForAsset(project, asset.reference()).diagnostics().stream()
                        .anyMatch(d ->
                                d.code().equals("empty_clip") && "p.animation".equals(d.module())));
    }

    @Test
    void generatedOriginsRejectStaleRevisionsAndReconnect() throws Exception {
        manual.execute(AnimationService.Request.save(project, uuid, null, document()));
        Files.writeString(root.resolve("src/mod.barrel"), "pub fn frame()->void;");
        String module = "b_" + uuid.toString().replace("-", "");
        Files.writeString(
                root.resolve("src/main.pbs"),
                "import { create_hero } from @app:generated/animations/"
                        + module
                        + ";\n[Frame] fn frame()->void { create_hero(1); }");
        var calls = new ArrayList<String>();
        var bridge =
                new p.studio.lsp.services.compiler.CompilerLanguageServiceBridge(
                        layouts, (r, id, p) -> calls.add(id + ":" + p));
        var context = new p.studio.lsp.messages.LspProjectContext("app", "pbs", root);
        try (var registry = new p.studio.lsp.services.compiler.ExternalSourceRegistry()) {
            String consumer = registry.connect(null, false);
            String text = Files.readString(root.resolve("src/main.pbs"));
            var navigation =
                    bridge.navigation(
                            context,
                            root.resolve("src/main.pbs").toUri().toString(),
                            text,
                            1,
                            29,
                            registry,
                            consumer);
            assertEquals(1, navigation.locations().size());
            String uri = navigation.locations().getFirst().uri();
            var content = registry.read(consumer, uri);
            var origin = content.descriptor().origins().getFirst();
            bridge.openAnimationOrigin(context, uri, origin.startOffset(), registry, consumer);
            assertEquals(List.of(uuid + ":/animators/0/id"), calls);
            registry.disconnect(consumer);
            registry.connect(consumer, false);
            bridge.openAnimationOrigin(context, uri, origin.startOffset(), registry, consumer);
            var current = manual.execute(AnimationService.Request.get(project, uuid)).view();
            var next = new AnimationDocument(1, uuid.toString(), document().bindings(), List.of());
            manual.execute(AnimationService.Request.save(project, uuid, current.revision(), next));
            assertThrows(
                    RuntimeException.class,
                    () ->
                            bridge.openAnimationOrigin(
                                    context, uri, origin.startOffset(), registry, consumer));
            assertEquals(2, calls.size());
        }
    }

    @Test
    void conflictsDriftAndExplicitRebindPreserveCanonicalBytes() throws Exception {
        var original = document();
        var saved =
                manual.execute(AnimationService.Request.save(project, uuid, null, original)).view();
        byte[] bytes = Files.readAllBytes(bankRoot.resolve(AnimationDocument.FILE_NAME));
        assertThrows(
                IllegalStateException.class,
                () -> manual.execute(AnimationService.Request.save(project, uuid, null, original)));
        assertArrayEquals(bytes, Files.readAllBytes(bankRoot.resolve(AnimationDocument.FILE_NAME)));
        ObjectNode manifest = (ObjectNode) mapper.readTree(bankRoot.resolve("asset.json").toFile());
        ((ObjectNode) manifest.path("artifacts").get(0)).put("index", 1);
        ((ObjectNode) manifest.path("artifacts").get(1)).put("index", 0);
        mapper.writeValue(bankRoot.resolve("asset.json").toFile(), manifest);
        var drift = manual.execute(AnimationService.Request.get(project, uuid)).view();
        assertTrue(drift.diagnostics().stream().anyMatch(d -> d.code().equals("binding_drift")));
        assertArrayEquals(bytes, Files.readAllBytes(bankRoot.resolve(AnimationDocument.FILE_NAME)));
        var prepared =
                manual.execute(
                                request(
                                        AnimationService.Operation.PREPARE_REBIND,
                                        saved.revision(),
                                        null,
                                        null,
                                        null))
                        .proposal();
        assertEquals(2, prepared.differences().size());
        assertThrows(
                IllegalStateException.class,
                () ->
                        manual.execute(
                                request(
                                        AnimationService.Operation.APPLY_REBIND,
                                        saved.revision(),
                                        prepared.document(),
                                        prepared.proposalHash(),
                                        "stale-bank")));
        assertArrayEquals(bytes, Files.readAllBytes(bankRoot.resolve(AnimationDocument.FILE_NAME)));
        var updated =
                manual.execute(
                                request(
                                        AnimationService.Operation.APPLY_REBIND,
                                        saved.revision(),
                                        prepared.document(),
                                        prepared.proposalHash(),
                                        prepared.bankRevision()))
                        .view();
        assertTrue(updated.diagnostics().isEmpty());
        assertNotEquals(saved.revision(), updated.revision());
    }

    @Test
    void concurrentCreatesAndLateCancelledCallbacksCannotOverwrite() throws Exception {
        var pool = Executors.newCachedThreadPool();
        try {
            var start = new CountDownLatch(1);
            var results = new ArrayList<Future<Boolean>>();
            for (int i = 0; i < 2; i++)
                results.add(
                        pool.submit(() -> {
                            start.await();
                            try {
                                manual.execute(
                                        AnimationService.Request.save(
                                                project, uuid, null, document()));
                                return true;
                            } catch (IllegalStateException conflict) {
                                return false;
                            }
                        }));
            start.countDown();
            int accepted = 0;
            for (var result : results) if (result.get(10, TimeUnit.SECONDS)) accepted++;
            assertEquals(1, accepted);
            byte[] original = Files.readAllBytes(bankRoot.resolve(AnimationDocument.FILE_NAME));
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var settled = new CountDownLatch(1);
            GlyphBankLayoutSource delayed =
                    new GlyphBankLayoutSource() {
                        public GlyphBankLayout resolve(Path path, UUID id) {
                            return layouts.resolve(path, id);
                        }

                        public <T> T withLayout(
                                Path path,
                                UUID id,
                                java.util.function.Function<GlyphBankLayout, T> work) {
                            return layouts.withLayout(
                                    path,
                                    id,
                                    bank -> {
                                        entered.countDown();
                                        try {
                                            release.await(10, TimeUnit.SECONDS);
                                            return work.apply(bank);
                                        } catch (InterruptedException error) {
                                            throw new RuntimeException(error);
                                        } finally {
                                            settled.countDown();
                                        }
                                    });
                        }
                    };
            var session = new DefaultAutomationSession(root, new ExecutorOperationExecutor(pool));
            var access = new ProjectAccessRegistry();
            access.register(
                    root, session::enterManual, () -> !session.snapshot().closed(), session);
            var taskService =
                    new TaskAnimationService(
                            access,
                            new ProjectCatalogService(
                                    root.getParent(),
                                    mapper,
                                    new ProjectLocalStudioSetupStore(mapper)),
                            new DefaultAnimationService(
                                    delayed, new PackerAssetCatalog(packer.workspaceService())));
            session.grant(false).toCompletableFuture().get();
            String task = session.acquire().task().value();
            String revision = AnimationRevision.of(original);
            var call =
                    pool.submit(() ->
                            taskService.execute(
                                    root,
                                    task,
                                    p ->
                                            AnimationService.Request.save(
                                                    p, uuid, revision, document())));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            session.reclaim().toCompletableFuture().get(5, TimeUnit.SECONDS);
            release.countDown();
            assertTrue(settled.await(5, TimeUnit.SECONDS));
            assertThrows(ExecutionException.class, () -> call.get(5, TimeUnit.SECONDS));
            assertArrayEquals(
                    original, Files.readAllBytes(bankRoot.resolve(AnimationDocument.FILE_NAME)));
            session.closeAsync().toCompletableFuture().get(5, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void excludedAndMalformedDefinitionsDoNotProduceStaleFactories() throws Exception {
        manual.execute(AnimationService.Request.save(project, uuid, null, document()));
        Files.writeString(root.resolve("src/mod.barrel"), "pub fn frame()->void;");
        Files.writeString(root.resolve("src/main.pbs"), "[Frame]fn frame()->void {}");
        Files.writeString(bankRoot.resolve(AnimationDocument.FILE_NAME), "{broken");
        var context =
                p.studio.compiler.models.BuilderPipelineContext.fromConfig(
                        new p.studio.compiler.messages.BuilderPipelineConfig(
                                false, root.toString()));
        context.glyphBankLayoutSource = layouts;
        var failed =
                p.studio.compiler.workspaces.BuilderPipelineService.INSTANCE.analyze(
                        context, p.studio.utilities.logs.LogAggregator.stdout());
        assertTrue(
                failed.diagnostics().stream()
                        .anyMatch(d -> d.getCode().equals("E_ANIMATION_SURFACE")));
        var registry =
                (ObjectNode) mapper.readTree(root.resolve("assets/.prometeu/index.json").toFile());
        ((ObjectNode) registry.path("assets").get(0)).put("included_in_build", false);
        mapper.writeValue(root.resolve("assets/.prometeu/index.json").toFile(), registry);
        assertTrue(
                new p.studio.compiler.workspaces.AssetSurfaceContextLoader(layouts)
                        .load(root, p.studio.compiler.FrontendRegistryService.getDefaultProvider())
                        .animations()
                        .isEmpty());
        assertNull(manual.execute(AnimationService.Request.get(project, uuid)).view().document());
    }

    @Test
    void taskToolsShareDocumentsPreviewAndExistingAuthority() throws Exception {
        var workers = Executors.newCachedThreadPool();
        var session = new DefaultAutomationSession(root, new ExecutorOperationExecutor(workers));
        var access = new ProjectAccessRegistry();
        access.register(root, session::enterManual, () -> !session.snapshot().closed(), session);
        var guarded = new ManualAnimationService(engine, access);
        var saved =
                guarded.execute(AnimationService.Request.save(project, uuid, null, document()))
                        .view();
        var preview =
                guarded.execute(request(AnimationService.Operation.PREVIEW, null, null, null, null))
                        .preview();
        var catalog =
                new ProjectCatalogService(
                        root.getParent(), mapper, new ProjectLocalStudioSetupStore(mapper));
        var tasks = new TaskAnimationService(access, catalog, engine);
        var tools =
                new McpToolRegistry(
                        new McpToolCatalog(mapper),
                        mapper,
                        McpAnimationTools.handlers(tasks, mapper));
        try {
            var args =
                    mapper.createObjectNode()
                            .put("projectRoot", root.toString())
                            .put("taskId", "stale")
                            .put("operation", "get")
                            .put("assetUuid", uuid.toString());
            assertEquals(
                    "INVALID_TASK",
                    tools.call("studio_animation_query", args)
                            .wire()
                            .path("structuredContent")
                            .path("error")
                            .path("code")
                            .asText());
            session.grant(false).toCompletableFuture().join();
            String task = session.acquire().task().value();
            args.put("taskId", task);
            assertThrows(
                    ControlDeniedException.class,
                    () -> guarded.execute(AnimationService.Request.get(project, uuid)));
            var get = tools.call("studio_animation_query", args).wire();
            assertFalse(get.path("isError").asBoolean(), get.toString());
            assertEquals(
                    saved.revision(),
                    get.path("structuredContent")
                            .path("value")
                            .path("view")
                            .path("revision")
                            .asText());
            args.put("operation", "preview")
                    .put("animatorId", "hero")
                    .put("clipName", "idle")
                    .put("elapsedTicks", 2L)
                    .put("paletteId", 0);
            var rendered = tools.call("studio_animation_query", args).wire();
            assertFalse(rendered.path("isError").asBoolean(), rendered.toString());
            assertArrayEquals(
                    preview.image().png(),
                    Base64.getDecoder()
                            .decode(rendered.path("content").get(1).path("data").asText()));
            assertEquals(
                    1,
                    rendered.path("structuredContent")
                            .path("value")
                            .path("preview")
                            .path("observation")
                            .path("glyphId")
                            .asInt());
            var save =
                    mapper.createObjectNode()
                            .put("projectRoot", root.toString())
                            .put("taskId", task)
                            .put("operation", "save")
                            .put("assetUuid", uuid.toString())
                            .put("expectedRevision", "stale");
            save.set("document", mapper.readTree(new AnimationCodec().encode(document())));
            assertEquals(
                    "ANIMATION_CONFLICT",
                    tools.call("studio_animation_update", save)
                            .wire()
                            .path("structuredContent")
                            .path("error")
                            .path("code")
                            .asText());
            save.put("expectedRevision", saved.revision());
            var published = tools.call("studio_animation_update", save).wire();
            assertFalse(published.path("isError").asBoolean(), published.toString());
            assertEquals(
                    document(),
                    new AnimationCodec()
                            .decode(
                                    published
                                            .path("structuredContent")
                                            .path("value")
                                            .path("view")
                                            .path("json")
                                            .asText()));
            session.release(session.snapshot().task())
                    .toCompletableFuture()
                    .get(5, TimeUnit.SECONDS);
            assertEquals(
                    "INVALID_TASK",
                    tools.call("studio_animation_update", save)
                            .wire()
                            .path("structuredContent")
                            .path("error")
                            .path("code")
                            .asText());
        } finally {
            session.closeAsync().toCompletableFuture().get(5, TimeUnit.SECONDS);
            workers.shutdownNow();
        }
    }
}
