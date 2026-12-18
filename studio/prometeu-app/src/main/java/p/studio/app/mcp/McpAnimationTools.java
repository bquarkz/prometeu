package p.studio.app.mcp;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Function;
import p.animation.AnimationCodec;
import p.studio.api.assets.animation.*;
import p.studio.api.automation.*;

/** Wire adaptation only; UI and AI call the same shared application service. */
public final class McpAnimationTools {
    private McpAnimationTools() {}

    public static Map<String, Function<JsonNode, McpToolResult>> handlers(
            AnimationTasks tasks, ObjectMapper mapper) {
        return Map.of(
                "studio_animation_query",
                args -> call(tasks, mapper, args),
                "studio_animation_update",
                args -> call(tasks, mapper, args));
    }

    private static McpToolResult call(AnimationTasks tasks, ObjectMapper mapper, JsonNode args) {
        try {
            var response =
                    tasks.execute(
                            Path.of(args.required("projectRoot").textValue()),
                            args.required("taskId").textValue(),
                            project ->
                                    new AnimationService.Request(
                                            AnimationService.Operation.valueOf(
                                                    args.required("operation")
                                                            .textValue()
                                                            .toUpperCase(Locale.ROOT)),
                                            project,
                                            args.has("assetUuid")
                                                    ? UUID.fromString(
                                                            args.get("assetUuid").textValue())
                                                    : null,
                                            text(args, "animatorId"),
                                            text(args, "clipName"),
                                            args.has("elapsedTicks")
                                                    ? args.get("elapsedTicks").longValue()
                                                    : null,
                                            args.has("paletteId")
                                                    ? args.get("paletteId").intValue()
                                                    : null,
                                            text(args, "expectedRevision"),
                                            args.has("document")
                                                    ? new AnimationCodec()
                                                            .decode(args.get("document").toString())
                                                    : null,
                                            text(args, "proposalHash"),
                                            text(args, "expectedBankRevision")));
            ObjectNode value = mapper.valueToTree(response);
            canonicalView(mapper, value.get("view"));
            if (value.path("definitions").isArray())
                for (var view : value.get("definitions")) canonicalView(mapper, view);
            if (response.proposal() != null)
                ((ObjectNode) value.get("proposal"))
                        .set(
                                "document",
                                mapper.readTree(
                                        new AnimationCodec()
                                                .encode(response.proposal().document())));
            if (response.preview() != null) ((ObjectNode) value.get("preview")).remove("image");
            return McpToolResult.successWithCapture(
                    mapper,
                    value,
                    response.preview() == null ? null : response.preview().image(),
                    false);
        } catch (ControlDeniedException | AutomationException authority) {
            throw authority;
        } catch (IllegalArgumentException invalid) {
            return McpToolResult.failure(
                    mapper,
                    new AutomationFailure(
                            AutomationFailure.Code.ANIMATION_INVALID, invalid.getMessage()));
        } catch (IllegalStateException conflict) {
            return McpToolResult.failure(
                    mapper,
                    new AutomationFailure(
                            conflict.getMessage() != null
                                            && conflict.getMessage().contains("conflict")
                                    ? AutomationFailure.Code.ANIMATION_CONFLICT
                                    : AutomationFailure.Code.INFRASTRUCTURE_FAILURE,
                            conflict.getMessage()));
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot encode animation response", failure);
        }
    }

    private static String text(JsonNode node, String field) {
        return node.hasNonNull(field) ? node.get(field).textValue() : null;
    }

    private static void canonicalView(ObjectMapper mapper, JsonNode view) throws IOException {
        if (view != null && view.isObject() && view.hasNonNull("document"))
            ((ObjectNode) view).set("document", mapper.readTree(view.required("json").asText()));
    }
}
