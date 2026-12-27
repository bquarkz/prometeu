package p.studio.core.project;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import p.studio.api.project.EditorScene.BehaviourReferenceProperty;
import p.studio.api.project.EditorScene.BehaviourReferenceTarget;
import p.studio.api.project.EditorScene.FieldIssue;
import p.studio.api.project.EditorScene.GameObject;
import p.studio.api.project.EditorScene.IntegerProperty;
import p.studio.api.project.EditorScene.PropertyKey;
import p.studio.api.project.EditorScene.Vector2;
import p.studio.api.project.EditorScene.Vector2Property;

/** One authoring layer, keyed by source GameObject ID, behaviour type and serialized field. */
final class PrefabFieldOverrides {
    private static final String KEY = "fieldOverrides";

    private PrefabFieldOverrides() {}

    static Map<PropertyKey, IntegerProperty> resolve(
            JsonNode layer, String sourceId, Map<PropertyKey, IntegerProperty> inherited) {
        return resolve(layer, sourceId, inherited, Set.of(), new ArrayList<>());
    }

    static Map<PropertyKey, IntegerProperty> resolve(
            JsonNode layer,
            String sourceId,
            Map<PropertyKey, IntegerProperty> inherited,
            Set<String> removed,
            List<FieldIssue> issues) {
        var overrides = childObject(childObject(layer, KEY), sourceId);
        var result = new LinkedHashMap<PropertyKey, IntegerProperty>();
        inherited.forEach((key, property) -> {
            if (removed.contains(key.behaviour())) return;
            var value = childObject(overrides, key.behaviour()).get(key.field());
            try {
                if (value != null && (!value.isIntegralNumber() || !value.canConvertToInt()))
                    throw new IllegalArgumentException("Expected integer");
                result.put(key, property.resolve(value == null ? null : value.intValue()));
            } catch (IllegalArgumentException failure) {
                issues.add(
                        new FieldIssue(
                                key,
                                value.toString(),
                                property.field().toString(),
                                failure.getMessage(),
                                true));
                result.put(key, property);
            }
        });
        return result;
    }

    static Map<PropertyKey, BehaviourReferenceProperty> resolveReferences(
            JsonNode layer,
            String sourceId,
            Map<PropertyKey, BehaviourReferenceProperty> inherited,
            Set<String> removed,
            UnaryOperator<BehaviourReferenceTarget> occurrenceTarget,
            List<FieldIssue> issues) {
        var overrides = childObject(childObject(layer, KEY), sourceId);
        var result = new LinkedHashMap<PropertyKey, BehaviourReferenceProperty>();
        inherited.forEach((key, property) -> {
            if (removed.contains(key.behaviour())) return;
            var value = childObject(overrides, key.behaviour()).get(key.field());
            var projected =
                    new BehaviourReferenceProperty(
                            property.field(), occurrenceTarget.apply(property.value()));
            try {
                result.put(
                        key,
                        projected.resolve(
                                value == null
                                        ? null
                                        : BehaviourSchemas.referenceTarget(
                                                value, key, property.field())));
            } catch (IllegalArgumentException failure) {
                issues.add(
                        new FieldIssue(
                                key,
                                value.toString(),
                                property.field().toString(),
                                failure.getMessage(),
                                true));
                result.put(key, projected);
            }
        });
        return result;
    }

    static Map<PropertyKey, Vector2Property> resolveVectors(
            JsonNode layer,
            String sourceId,
            Map<PropertyKey, Vector2Property> inherited,
            Set<String> removed,
            List<FieldIssue> issues) {
        var overrides = childObject(childObject(layer, KEY), sourceId);
        var result = new LinkedHashMap<PropertyKey, Vector2Property>();
        inherited.forEach((key, property) -> {
            if (removed.contains(key.behaviour())) return;
            var values = childObject(overrides, key.behaviour());
            var stored = values.get(key.field());
            try {
                var local =
                        stored == null
                                ? null
                                : BehaviourSchemas.vector(stored, sourceId + " " + key);
                if (stored == null
                        && key.behaviour().equals("SpriteRenderer")
                        && key.field().equals("pivot")
                        && (values.has("pivotX") || values.has("pivotY"))) {
                    var x = values.get("pivotX");
                    var y = values.get("pivotY");
                    if (x != null && (!x.isIntegralNumber() || !x.canConvertToInt())
                            || y != null && (!y.isIntegralNumber() || !y.canConvertToInt()))
                        throw new IllegalArgumentException("Invalid legacy pivot override");
                    local =
                            new Vector2(
                                    x == null ? property.value().x() : x.intValue(),
                                    y == null ? property.value().y() : y.intValue());
                }
                result.put(key, property.resolve(local));
            } catch (IllegalArgumentException failure) {
                issues.add(
                        new FieldIssue(
                                key,
                                stored == null ? values.toString() : stored.toString(),
                                property.field().toString(),
                                failure.getMessage(),
                                true));
                result.put(key, property);
            }
        });
        return result;
    }

    static void clearBehaviour(ObjectNode layer, String sourceId, String type) {
        if (layer.get(KEY) instanceof ObjectNode overrides
                && overrides.get(sourceId) instanceof ObjectNode node) {
            node.remove(type);
            if (node.isEmpty()) overrides.remove(sourceId);
            if (overrides.isEmpty()) layer.remove(KEY);
        }
    }

    private static JsonNode childObject(JsonNode parent, String key) {
        var node = parent.path(key);
        if (!node.isObject() && !node.isMissingNode())
            throw new IllegalArgumentException("Expected override object for " + key);
        return node;
    }

    static void edit(
            ObjectNode layer,
            String sourceId,
            GameObject previous,
            GameObject current,
            Map<PropertyKey, Integer> changes,
            Map<PropertyKey, BehaviourReferenceTarget> referenceChanges,
            Map<PropertyKey, Vector2> vectorChanges,
            Set<PropertyKey> resets) {
        if (changes.isEmpty()
                && referenceChanges.isEmpty()
                && vectorChanges.isEmpty()
                && resets.isEmpty()) return;
        var overrides = layer.withObjectProperty(KEY);
        var node = overrides.withObjectProperty(sourceId);
        changes.forEach((key, value) -> {
            if (resets.contains(key))
                throw new IllegalArgumentException("Cannot set and reset " + key);
            int checked =
                    editable(key, previous.properties(), current.properties())
                            .field()
                            .checked(value);
            node.withObjectProperty(key.behaviour()).put(key.field(), checked);
        });
        referenceChanges.forEach((key, target) -> {
            if (resets.contains(key))
                throw new IllegalArgumentException("Cannot set and reset " + key);
            editable(key, previous.references(), current.references());
            BehaviourSchemas.writeTarget(
                    node.withObjectProperty(key.behaviour()), key.field(), target);
        });
        vectorChanges.forEach((key, vector) -> {
            if (resets.contains(key))
                throw new IllegalArgumentException("Cannot set and reset " + key);
            editable(key, previous.vectors(), current.vectors()).field().checked(vector);
            var values = node.withObjectProperty(key.behaviour());
            BehaviourSchemas.writeVector(values, key.field(), vector);
            if (key.behaviour().equals("SpriteRenderer") && key.field().equals("pivot")) {
                values.remove("pivotX");
                values.remove("pivotY");
            }
        });
        for (var key : resets) {
            if (current.references().containsKey(key))
                editable(key, previous.references(), current.references());
            else if (current.vectors().containsKey(key))
                editable(key, previous.vectors(), current.vectors());
            else editable(key, previous.properties(), current.properties());
            var values = node.withObjectProperty(key.behaviour());
            values.remove(key.field());
            if (key.behaviour().equals("SpriteRenderer") && key.field().equals("pivot")) {
                values.remove("pivotX");
                values.remove("pivotY");
            }
            if (values.isEmpty()) node.remove(key.behaviour());
        }
        if (node.isEmpty()) overrides.remove(sourceId);
        if (overrides.isEmpty()) layer.remove(KEY);
    }

    private static <P> P editable(
            PropertyKey key, Map<PropertyKey, P> previous, Map<PropertyKey, P> current) {
        var property = current.get(key);
        if (property == null) throw new IllegalArgumentException("Unknown behaviour field: " + key);
        if (!property.equals(previous.get(key)))
            throw new IllegalStateException("Behaviour field has changed on disk: " + key);
        return property;
    }
}
