package p.studio.app.mcp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Path;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.function.Function;
import p.studio.api.assets.ImageComposition;
import p.studio.api.assets.ImageLibrary;
import p.studio.api.automation.AutomationFailure;
import p.studio.api.automation.ControlDeniedException;
import p.studio.app.install.ManagedStudioInstallation;
import p.studio.core.assets.ImageDraftStore;
import p.studio.core.project.ProjectAccessRegistry;

/** Image operations execute only inside the admitted project task. */
public final class McpImageAuthoringTools {
    private McpImageAuthoringTools() {}

    public static Map<String, Function<JsonNode, McpToolResult>> handlers(
            ProjectAccessRegistry projects, ObjectMapper json) {
        return Map.of(
                "studio_image_authoring",
                args -> {
                    try {
                        var value =
                                projects.runImageTask(
                                        Path.of(args.path("projectRoot").asText()),
                                        args.path("taskId").asText(),
                                        images -> {
                                            var library = images.library();
                                            var drafts = images.drafts();
                                            return switch (args.path("operation").asText()) {
                                                case "capabilities" ->
                                                        Map.of(
                                                                "bitmapSchemaVersion",
                                                                1,
                                                                "coordinates",
                                                                "whole-image pixels",
                                                                "providerExecution",
                                                                "client-coordinated",
                                                                "pixelboltAdapter",
                                                                "Pixelbolt 0.23.0, grid-only",
                                                                "adapterPath",
                                                                ManagedStudioInstallation
                                                                        .defaultRoot()
                                                                        .resolve(
                                                                                "current/tools/pixelbolt-adapter/index.mjs")
                                                                        .toString(),
                                                                "composition",
                                                                "shared palette and binary transparency");
                                                case "images" ->
                                                        Map.of("images", library.entries());
                                                case "image" -> {
                                                    var source =
                                                            library.get(required(args, "imageId"));
                                                    yield Map.of(
                                                            "source",
                                                            source,
                                                            "revision",
                                                            ImageDraftStore.bitmapRevision(
                                                                    source.bitmap()));
                                                }
                                                case "drafts" -> Map.of("drafts", drafts.list());
                                                case "draft" ->
                                                        Map.of(
                                                                "draft",
                                                                drafts.get(
                                                                        required(args, "draftId")));
                                                case "create" ->
                                                        Map.of(
                                                                "draft",
                                                                drafts.create(
                                                                        required(args, "name"),
                                                                        decode(
                                                                                json,
                                                                                args,
                                                                                "provenance",
                                                                                ImageLibrary
                                                                                        .Provenance
                                                                                        .class),
                                                                        decode(
                                                                                json,
                                                                                args,
                                                                                "composition",
                                                                                ImageComposition
                                                                                        .class)));
                                                case "update" ->
                                                        Map.of(
                                                                "draft",
                                                                drafts.update(
                                                                        required(args, "draftId"),
                                                                        revision(args),
                                                                        decode(
                                                                                json,
                                                                                args,
                                                                                "composition",
                                                                                ImageComposition
                                                                                        .class)));
                                                case "discard" -> {
                                                    drafts.discard(
                                                            required(args, "draftId"),
                                                            revision(args));
                                                    yield Map.of("discarded", true);
                                                }
                                                case "confirm" ->
                                                        Map.of(
                                                                "source",
                                                                drafts.confirm(
                                                                        required(args, "draftId"),
                                                                        revision(args)));
                                                default ->
                                                        throw new IllegalArgumentException(
                                                                "Unknown image operation");
                                            };
                                        });
                        return McpToolResult.success(json, (ObjectNode) json.valueToTree(value));
                    } catch (ControlDeniedException denied) {
                        throw denied;
                    } catch (IllegalArgumentException invalid) {
                        return McpToolResult.failure(
                                json,
                                new AutomationFailure(
                                        AutomationFailure.Code.IMAGE_INVALID,
                                        invalid.getMessage()));
                    } catch (NoSuchElementException missing) {
                        return McpToolResult.failure(
                                json,
                                new AutomationFailure(
                                        AutomationFailure.Code.REFERENCE_NOT_FOUND,
                                        missing.getMessage()));
                    } catch (IllegalStateException conflict) {
                        return McpToolResult.failure(
                                json,
                                new AutomationFailure(
                                        AutomationFailure.Code.IMAGE_CONFLICT,
                                        conflict.getMessage()));
                    }
                });
    }

    private static String required(JsonNode args, String field) {
        String value = args.path(field).asText();
        if (value.isBlank()) throw new IllegalArgumentException(field + " is required");
        return value;
    }

    private static long revision(JsonNode args) {
        if (!args.path("revision").isIntegralNumber()
                || !args.path("revision").canConvertToLong()
                || args.path("revision").asLong() < 1)
            throw new IllegalArgumentException("Positive revision required");
        return args.path("revision").asLong();
    }

    private static <T> T decode(ObjectMapper json, JsonNode args, String field, Class<T> type) {
        if (!args.hasNonNull(field)) throw new IllegalArgumentException(field + " is required");
        try {
            return json.treeToValue(args.get(field), type);
        } catch (JsonProcessingException failure) {
            throw new IllegalArgumentException("Invalid " + field, failure);
        }
    }
}
