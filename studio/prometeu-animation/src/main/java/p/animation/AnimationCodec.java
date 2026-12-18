package p.animation;

import static p.animation.AnimationDocument.*;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.io.IOException;
import java.util.*;

/** Strict UTF-8 JSON. Integer values never pass through floating point. */
public final class AnimationCodec {
    private final ObjectMapper mapper =
            new ObjectMapper()
                    .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                    .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    public AnimationDocument decode(String json) {
        try {
            JsonNode root = mapper.readTree(json);
            object(root, "", "schema_version", "bank_asset_uuid", "bindings", "animators");
            int version = integer(root.get("schema_version"), "/schema_version");
            if (version != 1) throw invalid("/schema_version", "Unsupported schema version");
            var bindings = new ArrayList<Binding>();
            int i = 0;
            for (var node : array(root.get("bindings"), "/bindings")) {
                String p = "/bindings/" + i++;
                object(node, p, "artifact_id", "glyph_id", "fingerprint");
                bindings.add(
                        new Binding(
                                string(node.get("artifact_id"), p + "/artifact_id"),
                                integer(node.get("glyph_id"), p + "/glyph_id"),
                                string(node.get("fingerprint"), p + "/fingerprint")));
            }
            var animators = new ArrayList<Animator>();
            i = 0;
            for (var node : array(root.get("animators"), "/animators")) {
                String p = "/animators/" + i++;
                object(node, p, "id", "initial_clip", "clips");
                var clips = new ArrayList<Clip>();
                int j = 0;
                for (var clip : array(node.get("clips"), p + "/clips")) {
                    String cp = p + "/clips/" + j++;
                    object(clip, cp, "name", "mode", "frames");
                    var frames = new ArrayList<Frame>();
                    int k = 0;
                    for (var frame : array(clip.get("frames"), cp + "/frames")) {
                        String fp = cp + "/frames/" + k++;
                        object(frame, fp, "artifact_id", "duration_ticks");
                        frames.add(
                                new Frame(
                                        string(frame.get("artifact_id"), fp + "/artifact_id"),
                                        exactLong(
                                                frame.get("duration_ticks"),
                                                fp + "/duration_ticks")));
                    }
                    clips.add(
                            new Clip(
                                    string(clip.get("name"), cp + "/name"),
                                    string(clip.get("mode"), cp + "/mode"),
                                    frames));
                }
                animators.add(
                        new Animator(
                                string(node.get("id"), p + "/id"),
                                string(node.get("initial_clip"), p + "/initial_clip"),
                                clips));
            }
            return new AnimationDocument(
                    version,
                    string(root.get("bank_asset_uuid"), "/bank_asset_uuid"),
                    bindings,
                    animators);
        } catch (IOException error) {
            throw invalid("", error.getMessage());
        }
    }

    public String encode(AnimationDocument document) {
        ObjectNode root = mapper.createObjectNode();
        root.put("schema_version", document.schemaVersion());
        root.put("bank_asset_uuid", document.bankAssetUuid());
        var bindings = root.putArray("bindings");
        for (var binding : document.bindings())
            bindings.addObject()
                    .put("artifact_id", binding.artifactId())
                    .put("glyph_id", binding.glyphId())
                    .put("fingerprint", binding.fingerprint());
        var animators = root.putArray("animators");
        for (var animator : document.animators()) {
            var node =
                    animators
                            .addObject()
                            .put("id", animator.id())
                            .put("initial_clip", animator.initialClip());
            var clips = node.putArray("clips");
            for (var clip : animator.clips()) {
                var c = clips.addObject().put("name", clip.name()).put("mode", clip.mode());
                var frames = c.putArray("frames");
                for (var frame : clip.frames())
                    frames.addObject()
                            .put("artifact_id", frame.artifactId())
                            .put("duration_ticks", frame.durationTicks());
            }
        }
        try {
            return mapper.writerWithDefaultPrettyPrinter().writeValueAsString(root) + "\n";
        } catch (IOException error) {
            throw new IllegalStateException(error);
        }
    }

    private static void object(JsonNode value, String pointer, String... names) {
        if (value == null || !value.isObject()) throw invalid(pointer, "Expected object");
        var expected = Set.of(names);
        var keys = value.fieldNames();
        while (keys.hasNext()) {
            var key = keys.next();
            if (!expected.contains(key)) throw invalid(pointer + "/" + key, "Unknown field");
        }
        for (var name : names)
            if (!value.has(name)) throw invalid(pointer + "/" + name, "Missing required field");
    }

    private static JsonNode array(JsonNode node, String pointer) {
        if (node == null || !node.isArray()) throw invalid(pointer, "Expected array");
        return node;
    }

    private static String string(JsonNode node, String pointer) {
        if (node == null || !node.isTextual()) throw invalid(pointer, "Expected string");
        String text = node.textValue();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= text.length() || !Character.isLowSurrogate(text.charAt(++i)))
                    throw invalid(pointer, "Unpaired Unicode surrogate");
            } else if (Character.isLowSurrogate(c))
                throw invalid(pointer, "Unpaired Unicode surrogate");
        }
        return text;
    }

    private static long exactLong(JsonNode node, String pointer) {
        if (node == null || !node.isIntegralNumber() || !node.canConvertToLong())
            throw invalid(pointer, "Expected exact signed 64-bit integer");
        return node.longValue();
    }

    private static int integer(JsonNode node, String pointer) {
        long value = exactLong(node, pointer);
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE)
            throw invalid(pointer, "Integer out of range");
        return (int) value;
    }

    private static IllegalArgumentException invalid(String pointer, String message) {
        return new IllegalArgumentException(pointer + ": " + message);
    }
}
