package p.studio.core.project;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import p.studio.api.project.ArenaBehaviourProvider;
import p.studio.api.project.EditorScene.BehaviourReferenceField;
import p.studio.api.project.EditorScene.BehaviourReferenceProperty;
import p.studio.api.project.EditorScene.BehaviourReferenceTarget;
import p.studio.api.project.EditorScene.FieldIssue;
import p.studio.api.project.EditorScene.GameObject;
import p.studio.api.project.EditorScene.IntegerField;
import p.studio.api.project.EditorScene.IntegerProperty;
import p.studio.api.project.EditorScene.PropertyKey;
import p.studio.api.project.EditorScene.Vector2;
import p.studio.api.project.EditorScene.Vector2Property;
import p.studio.api.project.ProjectDependencyRoots;

/** Loads each attached behaviour's optional authoring schema once per Arena read or edit. */
final class BehaviourSchemas {
    private final Path project;
    private final Path directory;
    private final ObjectMapper json;
    private final Source source;
    private Map<String, Path> files;
    private final Map<String, Map<String, IntegerField>> schemas = new HashMap<>();

    @FunctionalInterface
    interface Source {
        Map<String, ArenaBehaviourProvider.Schema> discover(Path project, JsonNode descriptor);
    }

    static Source forProvider(ArenaBehaviourProvider provider) {
        Objects.requireNonNull(provider, "provider");
        return (project, descriptor) -> {
            var layout = ProjectDependencyRoots.layoutForProject(project);
            return provider.discover(
                    project,
                    descriptor.path("stdlib").asInt(1),
                    descriptor.path("target").asText("Game"),
                    layout.dependencies(),
                    layout.sourceRoots());
        };
    }

    static final Source MANIFEST_LANGUAGE =
            (project, descriptor) ->
                    forProvider(
                                    ArenaBehaviourProvider.forLanguage(
                                            descriptor.path("language").asText()))
                            .discover(project, descriptor);

    BehaviourSchemas(Path project, ObjectMapper json, Source source) {
        this.project = project;
        this.directory = project.resolve("behaviours");
        this.json = json;
        this.source = source;
    }

    private final Map<JsonNode, List<FieldIssue>> issues = new IdentityHashMap<>();

    void resetIssues(JsonNode object) {
        issues.remove(object);
    }

    List<FieldIssue> issues(JsonNode object, List<String> types) {
        addDiscoveryIssues(object, types);
        return List.copyOf(issues.getOrDefault(object, List.of()));
    }

    private void invalid(
            JsonNode object,
            PropertyKey key,
            JsonNode stored,
            Object schema,
            IllegalArgumentException failure) {
        issues.computeIfAbsent(object, ignored -> new ArrayList<>())
                .add(
                        new FieldIssue(
                                key,
                                stored == null ? "null" : stored.toString(),
                                schema.toString(),
                                failure.getMessage(),
                                false));
    }

    private Map<String, ArenaBehaviourProvider.Schema> declarations;
    private String discoveryFailure;

    Map<String, ArenaBehaviourProvider.Schema> declarations() {
        if (declarations != null) return declarations;
        var manifest = project.resolve("prometeu.json");
        declarations = Map.of();
        if (!Files.isRegularFile(manifest)) return declarations;
        try (var input = Files.newInputStream(manifest)) {
            var descriptor = json.readTree(input);
            var discovered = source.discover(project, descriptor);
            declarations =
                    discovered.isEmpty()
                            ? discovered
                            : ProjectFieldLabels.resolve(project, discovered);
            return declarations;
        } catch (IOException failure) {
            throw new UncheckedIOException("Reading project manifest " + manifest, failure);
        } catch (IllegalArgumentException | UncheckedIOException failure) {
            discoveryFailure = failure.getMessage();
            return declarations;
        }
    }

    void addDiscoveryIssues(JsonNode object, List<String> types) {
        declarations();
        if (discoveryFailure == null) return;
        for (var type : types)
            issues.computeIfAbsent(object, ignored -> new ArrayList<>())
                    .add(
                            new FieldIssue(
                                    new PropertyKey(type, ""), "", "", discoveryFailure, false));
    }

    Map<PropertyKey, IntegerProperty> properties(List<String> types, JsonNode object) {
        var result = new LinkedHashMap<PropertyKey, IntegerProperty>();
        var overrides = object.path("behaviourProperties");
        for (String type : types) {
            var fields = schemas.computeIfAbsent(type, this::read);
            if (fields.isEmpty()) continue;
            var values = overrides.path(type);
            if ((!overrides.isMissingNode() && !overrides.isObject())
                    || (!values.isMissingNode() && !values.isObject()))
                throw new IllegalArgumentException(
                        "Expected behaviour properties on " + object.path("id") + " for " + type);
            fields.forEach((name, field) -> {
                var stored = values.get(name);
                var key = new PropertyKey(type, name);
                try {
                    int value =
                            stored == null
                                    ? field.defaultValue()
                                    : integer(stored, type + "." + name);
                    result.put(key, new IntegerProperty(field, value));
                } catch (IllegalArgumentException failure) {
                    invalid(object, key, stored, field, failure);
                    result.put(key, new IntegerProperty(field, field.defaultValue()));
                }
            });
        }
        return result;
    }

    Map<PropertyKey, BehaviourReferenceProperty> references(List<String> types, JsonNode object) {
        var result = new LinkedHashMap<PropertyKey, BehaviourReferenceProperty>();
        var declarations = declarations();
        for (String type : types) {
            var schema = declarations.get(type);
            if (schema == null || schema.references().isEmpty()) continue;
            var overrides = object.path("behaviourProperties");
            var values = overrides.path(type);
            if ((!overrides.isMissingNode() && !overrides.isObject())
                    || (!values.isMissingNode() && !values.isObject()))
                throw new IllegalArgumentException(
                        "Expected behaviour properties on " + object.path("id") + " for " + type);
            schema.references()
                    .forEach((name, field) -> {
                        var key = new PropertyKey(type, name);
                        try {
                            result.put(
                                    key,
                                    new BehaviourReferenceProperty(
                                            field, referenceTarget(values.get(name), key, field)));
                        } catch (IllegalArgumentException failure) {
                            invalid(object, key, values.get(name), field, failure);
                            result.put(
                                    key,
                                    new BehaviourReferenceProperty(
                                            field, new BehaviourReferenceTarget(null)));
                        }
                    });
        }
        return result;
    }

    Map<PropertyKey, Vector2Property> vectors(List<String> types, JsonNode object) {
        var result = new LinkedHashMap<PropertyKey, Vector2Property>();
        for (String type : types) {
            var schema = declarations().get(type);
            if (schema == null) continue;
            var values = object.path("behaviourProperties").path(type);
            schema.vectors()
                    .forEach((name, field) -> {
                        var stored = values.get(name);
                        var key = new PropertyKey(type, name);
                        try {
                            var value =
                                    stored == null
                                            ? field.defaultValue()
                                            : vector(stored, type + "." + name);
                            if (stored == null
                                    && type.equals("SpriteRenderer")
                                    && name.equals("pivot")
                                    && (values.has("pivotX") || values.has("pivotY")))
                                value =
                                        new Vector2(
                                                values.has("pivotX")
                                                        ? integer(values.get("pivotX"), "pivotX")
                                                        : 0,
                                                values.has("pivotY")
                                                        ? integer(values.get("pivotY"), "pivotY")
                                                        : 0);
                            result.put(key, new Vector2Property(field, field.checked(value)));
                        } catch (IllegalArgumentException failure) {
                            invalid(object, key, stored == null ? values : stored, field, failure);
                            result.put(key, new Vector2Property(field, field.defaultValue()));
                        }
                    });
        }
        return result;
    }

    static Vector2 vector(JsonNode node, String location) {
        if (!node.isObject() || !node.has("x") || !node.has("y"))
            throw new IllegalArgumentException("Expected vector for " + location);
        return new Vector2(
                integer(node.get("x"), location + ".x"), integer(node.get("y"), location + ".y"));
    }

    static void writeVector(ObjectNode values, String name, Vector2 value) {
        values.putObject(name).put("x", value.x()).put("y", value.y());
    }

    void editVectors(
            ObjectNode object,
            GameObject previous,
            List<String> types,
            Map<PropertyKey, Vector2> changes) {
        var current = vectors(types, object);
        changes.forEach((key, value) -> {
            var property = current.get(key);
            if (property == null || !property.equals(previous.vectors().get(key)))
                throw new IllegalStateException("Behaviour field has changed on disk: " + key);
            property.field().checked(value);
            var stored =
                    object.withObjectProperty("behaviourProperties")
                            .withObjectProperty(key.behaviour());
            writeVector(stored, key.field(), value);
            if (key.behaviour().equals("SpriteRenderer") && key.field().equals("pivot")) {
                stored.remove("pivotX");
                stored.remove("pivotY");
            }
        });
    }

    static BehaviourReferenceTarget referenceTarget(
            JsonNode value, PropertyKey key, BehaviourReferenceField field) {
        if (value == null || value.isNull()) return new BehaviourReferenceTarget(null);
        if (field.bankRoute() != null) {
            if (!value.path("bank").isTextual() || !value.path("member").isTextual())
                throw new IllegalArgumentException(
                        "Expected bank and member identities for " + key);
            return BehaviourReferenceTarget.member(
                    UUID.fromString(value.get("bank").textValue()),
                    value.get("member").textValue());
        }
        if (!value.isTextual())
            throw new IllegalArgumentException("Expected reference target object ID for " + key);
        return new BehaviourReferenceTarget(value.textValue());
    }

    void edit(
            ObjectNode object,
            GameObject previous,
            List<String> types,
            Map<PropertyKey, Integer> changes,
            Map<PropertyKey, BehaviourReferenceTarget> referenceChanges) {
        if (changes.isEmpty() && referenceChanges.isEmpty()) return;
        var current = properties(types, object);
        changes.forEach((key, value) -> {
            var property = current.get(key);
            if (property == null || !property.equals(previous.properties().get(key)))
                throw new IllegalStateException("Behaviour field has changed on disk: " + key);
            property.field().checked(value);
            var overrides = object.withObjectProperty("behaviourProperties");
            var values = overrides.withObjectProperty(key.behaviour());
            if (value == property.field().defaultValue()) {
                values.remove(key.field());
                if (values.isEmpty()) overrides.remove(key.behaviour());
                if (overrides.isEmpty()) object.remove("behaviourProperties");
            } else {
                values.put(key.field(), value);
            }
        });
        if (!referenceChanges.isEmpty()) {
            var currentReferences = references(types, object);
            referenceChanges.forEach((key, target) -> {
                var property = currentReferences.get(key);
                if (property == null || !property.equals(previous.references().get(key)))
                    throw new IllegalStateException("Behaviour field has changed on disk: " + key);
                var overrides = object.withObjectProperty("behaviourProperties");
                var values = overrides.withObjectProperty(key.behaviour());
                if (target.objectId() == null && target.bankId() == null) {
                    values.remove(key.field());
                    if (values.isEmpty()) overrides.remove(key.behaviour());
                    if (overrides.isEmpty()) object.remove("behaviourProperties");
                } else {
                    writeTarget(values, key.field(), target);
                }
            });
        }
    }

    static void writeTarget(ObjectNode values, String name, BehaviourReferenceTarget target) {
        if (target.bankId() == null) values.put(name, target.objectId());
        else
            values.putObject(name)
                    .put("bank", target.bankId().toString())
                    .put("member", target.memberId());
    }

    private Map<String, IntegerField> read(String type) {
        var declared = declarations().get(type);
        if (declared != null) return declared.fields();
        if (files == null) files = schemaFiles();
        var path = files.get(type);
        if (path == null) return Map.of();
        try (var input = Files.newInputStream(path)) {
            var schema = json.readTree(input);
            if (schema == null || !schema.path("fields").isArray())
                throw new IllegalArgumentException("Expected fields array in " + path);
            var fields = new LinkedHashMap<String, IntegerField>();
            for (var field : schema.get("fields")) {
                var name = field.path("id").textValue();
                if (name == null || name.isBlank() || fields.containsKey(name))
                    throw new IllegalArgumentException("Missing or duplicate field id in " + path);
                if (!"int".equals(field.path("type").textValue()))
                    throw new IllegalArgumentException(
                            "Unsupported field type for " + type + "." + name);
                var labels = new HashMap<String, String>();
                var label = field.path("label");
                if (!label.isMissingNode() && !label.isObject())
                    throw new IllegalArgumentException("Expected labels for " + name);
                label.properties()
                        .forEach(entry -> {
                            if (!entry.getValue().isTextual())
                                throw new IllegalArgumentException("Invalid label for " + name);
                            labels.put(entry.getKey(), entry.getValue().textValue());
                        });
                int minimum =
                        field.has("min")
                                ? integer(field.get("min"), name + ".min")
                                : Integer.MIN_VALUE;
                fields.put(
                        name,
                        new IntegerField(
                                labels,
                                minimum,
                                integer(field.path("default"), name + ".default")));
            }
            return fields;
        } catch (IOException failure) {
            throw new UncheckedIOException("Reading behaviour schema " + path, failure);
        }
    }

    private Map<String, Path> schemaFiles() {
        if (Files.isSymbolicLink(directory)) return Map.of();
        try (var entries = Files.list(directory)) {
            var result = new HashMap<String, Path>();
            entries.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                    .forEach(path -> {
                        String name = path.getFileName().toString();
                        if (name.endsWith(".json"))
                            result.put(name.substring(0, name.length() - ".json".length()), path);
                    });
            return result;
        } catch (NoSuchFileException absent) {
            return Map.of();
        } catch (IOException failure) {
            throw new UncheckedIOException("Listing behaviour schemas in " + directory, failure);
        }
    }

    private static int integer(JsonNode value, String name) {
        if (!value.isIntegralNumber() || !value.canConvertToInt())
            throw new IllegalArgumentException("Expected int for " + name);
        return value.intValue();
    }
}
