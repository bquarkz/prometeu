package p.studio.app.mcp;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.assets.ImageComposition;
import p.studio.api.assets.ImageLibrary;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.core.assets.FileImageLibrary;
import p.studio.core.assets.ImageDraftStore;
import p.studio.core.project.ProjectAccessRegistry;
import p.studio.core.session.DefaultAutomationSession;

class McpImageAuthoringToolsTest {
    @TempDir Path root;

    @Test
    void taskAndUiShareDraftAndOnlyCurrentTaskCanConfirm() {
        var executor = Executors.newFixedThreadPool(2);
        var automation =
                new DefaultAutomationSession(root, new ExecutorOperationExecutor(executor));
        var access = new ProjectAccessRegistry();
        var registration = access.register(root, automation::enterManual, () -> true, automation);
        var library =
                new FileImageLibrary(
                        root,
                        path ->
                                access.imageTaskAdmitted(path)
                                        ? () -> {}
                                        : access.enterManual(path));
        var drafts = new ImageDraftStore(library);
        access.registerImages(root, library, drafts);
        var json = new ObjectMapper();
        var registry =
                new McpToolRegistry(
                        new McpToolCatalog(json),
                        json,
                        McpImageAuthoringTools.handlers(access, json));
        try {
            assertTrue(automation.grant(false).toCompletableFuture().join().success());
            String task = automation.acquire().task().value();
            var colors = List.of("00000000", "FFFFFFFF");
            var bitmap = new ImageLibrary.Bitmap(1, 1, 1, colors, List.of(List.of(1)));
            var composition =
                    new ImageComposition(
                            1,
                            1,
                            colors,
                            0,
                            List.of(
                                    new ImageComposition.Frame(
                                            100,
                                            List.of(
                                                    new ImageComposition.Layer(
                                                            null, null, 0, 0, bitmap)))));
            var args =
                    json.createObjectNode()
                            .put("projectRoot", root.toString())
                            .put("taskId", task)
                            .put("operation", "create")
                            .put("name", "Glow");
            args.set("composition", json.valueToTree(composition));
            args.set(
                    "provenance",
                    json.valueToTree(
                            new ImageLibrary.Provenance("Pixelbolt", "0.23.0", null, null, null)));
            var response = registry.call("studio_image_authoring", args).wire();
            assertFalse(response.path("isError").asBoolean(), response.toString());
            var result = response.path("structuredContent").path("value").path("draft");
            assertEquals(1, drafts.list().size());
            assertEquals(result.path("id").asText(), drafts.list().getFirst().id());
            var confirm =
                    json.createObjectNode()
                            .put("projectRoot", root.toString())
                            .put("taskId", "wrong")
                            .put("operation", "confirm")
                            .put("draftId", result.path("id").asText())
                            .put("revision", 1);
            assertTrue(
                    registry.call("studio_image_authoring", confirm)
                            .wire()
                            .path("isError")
                            .asBoolean());
            assertEquals(1, drafts.list().size());
            confirm.put("taskId", task);
            confirm.put("revision", 2);
            assertEquals(
                    "IMAGE_CONFLICT",
                    registry.call("studio_image_authoring", confirm)
                            .wire()
                            .path("structuredContent")
                            .path("error")
                            .path("code")
                            .asText());
            confirm.put("revision", 1);
            var saved =
                    registry.call("studio_image_authoring", confirm)
                            .wire()
                            .path("structuredContent")
                            .path("value")
                            .path("source");
            assertFalse(saved.path("id").asText().isBlank());
            assertTrue(drafts.list().isEmpty());
            var inspect =
                    json.createObjectNode()
                            .put("projectRoot", root.toString())
                            .put("taskId", task)
                            .put("operation", "image")
                            .put("imageId", saved.path("id").asText());
            assertEquals(
                    "Glow",
                    registry.call("studio_image_authoring", inspect)
                            .wire()
                            .path("structuredContent")
                            .path("value")
                            .path("source")
                            .path("displayName")
                            .asText());
        } finally {
            automation.closeAsync().toCompletableFuture().join();
            registration.unsubscribe();
            executor.shutdownNow();
        }
    }

    @Test
    @Tag("integration")
    void wholeImagePassesThroughPixelboltAndBackToTheSharedDraft() throws Exception {
        String pixelbolt = System.getenv("PIXELBOLT_ROOT");
        Assumptions.assumeTrue(
                pixelbolt != null && !pixelbolt.isBlank(),
                "PIXELBOLT_ROOT is needed for the provider integration");
        var executor = Executors.newFixedThreadPool(2);
        var automation =
                new DefaultAutomationSession(root, new ExecutorOperationExecutor(executor));
        var access = new ProjectAccessRegistry();
        var registration = access.register(root, automation::enterManual, () -> true, automation);
        var library =
                new FileImageLibrary(
                        root,
                        path ->
                                access.imageTaskAdmitted(path)
                                        ? () -> {}
                                        : access.enterManual(path));
        var drafts = new ImageDraftStore(library);
        access.registerImages(root, library, drafts);
        var json = new ObjectMapper();
        var registry =
                new McpToolRegistry(
                        new McpToolCatalog(json),
                        json,
                        McpImageAuthoringTools.handlers(access, json));
        try {
            var colors = List.of("00000000", "FFFFFFFF", "FF0000FF");
            var rows = IntStream.range(0, 8).mapToObj(y -> Collections.nCopies(8, 1)).toList();
            var bitmap = new ImageLibrary.Bitmap(1, 8, 8, colors, rows);
            var base =
                    library.confirm(
                            new ImageLibrary.Source(
                                    UUID.randomUUID().toString(),
                                    null,
                                    8,
                                    8,
                                    8,
                                    List.of(),
                                    null,
                                    bitmap,
                                    "Base",
                                    new ImageLibrary.Provenance("test", "1", null, null, null)));
            assertTrue(automation.grant(false).toCompletableFuture().join().success());
            String task = automation.acquire().task().value();
            var inspect =
                    json.createObjectNode()
                            .put("projectRoot", root.toString())
                            .put("taskId", task)
                            .put("operation", "image")
                            .put("imageId", base.id());
            var source =
                    registry.call("studio_image_authoring", inspect)
                            .wire()
                            .path("structuredContent")
                            .path("value");
            String revision = source.path("revision").asText();
            var adapterInput = json.createObjectNode();
            adapterInput.set("bitmap", source.path("source").path("bitmap"));
            adapterInput.put("transparentIndex", 0);
            var frame =
                    adapterInput
                            .putArray("frames")
                            .addObject()
                            .put("name", "base")
                            .put("durationMs", 150);
            var grid = frame.putArray("ops").addObject().put("op", "grid").put("x", 0).put("y", 0);
            for (int y = 0; y < 8; y++) grid.withArray("rows").add("bbbbbbbb");
            var first = renderAdapter(json, pixelbolt, adapterInput);
            access.runImageTask(
                    root,
                    task,
                    images ->
                            images.library()
                                    .saveCrops(
                                            base.id(),
                                            List.of(
                                                    new ImageLibrary.Crop(
                                                            UUID.randomUUID().toString(),
                                                            0,
                                                            0,
                                                            8,
                                                            8))));
            var afterCrop =
                    registry.call("studio_image_authoring", inspect)
                            .wire()
                            .path("structuredContent")
                            .path("value");
            assertEquals(revision, afterCrop.path("revision").asText());
            adapterInput.set("bitmap", afterCrop.path("source").path("bitmap"));
            assertEquals(first, renderAdapter(json, pixelbolt, adapterInput));
            var produced =
                    json.treeToValue(
                            first.path("frames").get(0).path("bitmap"), ImageLibrary.Bitmap.class);
            assertEquals(bitmap, produced);
            var overlayRows =
                    IntStream.range(0, 8)
                            .mapToObj(y ->
                                    IntStream.range(0, 8)
                                            .mapToObj(x -> x == 1 && y == 1 ? 2 : 0)
                                            .toList())
                            .toList();
            var overlay = new ImageLibrary.Bitmap(1, 8, 8, colors, overlayRows);
            var baseLayer = new ImageComposition.Layer(base.id(), revision, 0, 0, bitmap);
            var effect = new ImageComposition.Layer(null, null, 0, 0, overlay);
            var composition =
                    new ImageComposition(
                            8,
                            8,
                            colors,
                            0,
                            List.of(
                                    new ImageComposition.Frame(150, List.of(baseLayer, effect)),
                                    new ImageComposition.Frame(300, List.of(baseLayer))));
            var create =
                    json.createObjectNode()
                            .put("projectRoot", root.toString())
                            .put("taskId", task)
                            .put("operation", "create")
                            .put("name", "Idle");
            create.set(
                    "provenance",
                    json.valueToTree(
                            new ImageLibrary.Provenance(
                                    "Pixelbolt", "0.23.0", base.id(), revision, null)));
            create.set("composition", json.valueToTree(composition));
            var initial =
                    registry.call("studio_image_authoring", create)
                            .wire()
                            .path("structuredContent")
                            .path("value")
                            .path("draft");
            var before = drafts.get(initial.path("id").asText());
            assertEquals(2, before.frames().getFirst().rows().get(1).get(1));
            var moved =
                    new ImageComposition(
                            8,
                            8,
                            colors,
                            0,
                            List.of(
                                    new ImageComposition.Frame(
                                            150,
                                            List.of(
                                                    baseLayer,
                                                    new ImageComposition.Layer(
                                                            null, null, -1, 0, overlay))),
                                    composition.frames().get(1)));
            var update =
                    json.createObjectNode()
                            .put("projectRoot", root.toString())
                            .put("taskId", task)
                            .put("operation", "update")
                            .put("draftId", before.id())
                            .put("revision", before.revision());
            update.set("composition", json.valueToTree(moved));
            var revised =
                    registry.call("studio_image_authoring", update)
                            .wire()
                            .path("structuredContent")
                            .path("value")
                            .path("draft");
            var reviewed = drafts.get(before.id());
            assertEquals(2, reviewed.frames().getFirst().rows().get(1).get(0));
            assertEquals(before.frames().get(1), reviewed.frames().get(1));
            assertEquals(bitmap, baseLayer.bitmap());
            var confirm =
                    json.createObjectNode()
                            .put("projectRoot", root.toString())
                            .put("taskId", task)
                            .put("operation", "confirm")
                            .put("draftId", before.id())
                            .put("revision", before.revision());
            assertEquals(
                    "IMAGE_CONFLICT",
                    registry.call("studio_image_authoring", confirm)
                            .wire()
                            .path("structuredContent")
                            .path("error")
                            .path("code")
                            .asText());
            confirm.put("revision", revised.path("revision").asLong());
            var saved =
                    registry.call("studio_image_authoring", confirm)
                            .wire()
                            .path("structuredContent")
                            .path("value")
                            .path("source");
            String id = saved.path("id").asText();
            assertFalse(id.isBlank());
            automation.release(automation.snapshot().task()).toCompletableFuture().join();
            var reopened = new FileImageLibrary(root, ignored -> () -> {}).get(id);
            assertEquals(reviewed.frames(), reopened.sequence().frames());
            assertEquals(moved, reopened.sequence().composition());
        } finally {
            automation.closeAsync().toCompletableFuture().join();
            registration.unsubscribe();
            executor.shutdownNow();
        }
    }

    private static JsonNode renderAdapter(ObjectMapper json, String pixelbolt, JsonNode input)
            throws Exception {
        var process =
                new ProcessBuilder("node", "../tools/pixelbolt-adapter/index.mjs", pixelbolt)
                        .start();
        try (var out = process.getOutputStream()) {
            out.write(json.writeValueAsBytes(input));
        }
        byte[] stdout = process.getInputStream().readAllBytes();
        String stderr = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), stderr);
        return json.readTree(stdout);
    }
}
