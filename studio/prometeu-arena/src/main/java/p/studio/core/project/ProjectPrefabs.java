package p.studio.core.project;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;
import p.studio.api.project.EditorScene;
import p.studio.api.project.EditorScene.BehaviourReferenceTarget;
import p.studio.api.project.EditorScene.GameObject;
import p.studio.api.project.EditorScene.Prefab;
import p.studio.api.project.EditorScene.PrefabLink;
import p.studio.api.project.GameObjectDocument.InvalidDocument;

/** Project-owned source trees. A single Arena read resolves each referenced source once. */
final class ProjectPrefabs {
    record Source(Prefab asset, GameObject root) {}

    private final Path directory;
    private final Map<UUID, Source> sources = new HashMap<>();

    ProjectPrefabs(Path directory) {
        this.directory = directory;
    }

    Path path(UUID id) {
        return directory.resolve(id + ".json");
    }

    List<Prefab> list() {
        if (Files.isSymbolicLink(directory))
            throw new IllegalArgumentException("Invalid prefab directory");
        try (var files = Files.newDirectoryStream(directory, "*.json")) {
            var result = new ArrayList<Prefab>();
            for (var file : files) {
                if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue;
                var name = file.getFileName().toString();
                var id = UUID.fromString(name.substring(0, name.length() - 5));
                try {
                    var document = ProjectSceneFiles.readDocument(file);
                    var label = document.path("name").textValue();
                    result.add(
                            new Prefab(
                                    id, label == null || label.isBlank() ? id.toString() : label));
                } catch (InvalidDocument invalid) {
                    // Keep the source reachable so its authoring diagnostic can be inspected.
                    result.add(new Prefab(id, id.toString()));
                }
            }
            result.sort(Comparator.comparing(Prefab::name, String.CASE_INSENSITIVE_ORDER));
            return List.copyOf(result);
        } catch (NoSuchFileException absent) {
            return List.of();
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    static Prefab descriptor(UUID id, ObjectNode document) {
        String name = document.path("name").textValue();
        if (name == null || name.isBlank() || document.withArray("gameObjects").size() != 1)
            throw new InvalidDocument("Expected one root and a prefab name for " + id);
        return new Prefab(id, name);
    }

    Source source(UUID id, BehaviourSchemas schemas) {
        return sources.computeIfAbsent(
                id,
                key -> {
                    var file = path(key);
                    var document = ProjectSceneFiles.readDocument(file);
                    var asset = descriptor(key, document);
                    var roots =
                            ProjectSceneFiles.objects(
                                    document.get("gameObjects"), new HashSet<>(), schemas, null);
                    return new Source(asset, roots.getFirst());
                });
    }

    Prefab create(String name, ObjectNode local, BehaviourSchemas schemas) {
        name = name.strip();
        if (name.isEmpty() || name.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("Expected a prefab name");
        for (var existing : list())
            if (existing.name().equalsIgnoreCase(name))
                throw new IllegalArgumentException("Prefab already exists: " + name);
        var prefab = new Prefab(UUID.randomUUID(), name);
        var document = ProjectSceneFiles.JSON.createObjectNode().put("name", name);
        var root = local.deepCopy();
        root.remove("transform");
        root.put("name", name);
        var roots = document.putArray("gameObjects").add(root);
        ProjectSceneFiles.objects(roots, new HashSet<>(), schemas, null);
        try {
            Files.createDirectories(directory);
            ProjectSceneFiles.publish(path(prefab.id()), document, false);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        return prefab;
    }

    Prefab extract(
            String name,
            ObjectNode original,
            GameObject subtree,
            ObjectNode overrides,
            BehaviourSchemas schemas) {
        var ids = new HashSet<String>();
        gatherIds(subtree, ids);
        var source = original.deepCopy();
        extractReferenceOverrides(source, subtree, ids, overrides);
        return create(name, source, schemas);
    }

    private static void gatherIds(GameObject subtree, Set<String> ids) {
        ids.add(subtree.id());
        for (var child : subtree.children()) gatherIds(child, ids);
    }

    private static void extractReferenceOverrides(
            ObjectNode source, GameObject object, Set<String> ids, ObjectNode overrides) {
        if (source.has("prefab"))
            throw new IllegalArgumentException("Nested prefab instances are unsupported");
        object.references()
                .forEach((key, property) -> {
                    String target = property.value().objectId();
                    if (target == null || ids.contains(target)) return;
                    var properties = (ObjectNode) source.get("behaviourProperties");
                    var values = (ObjectNode) properties.get(key.behaviour());
                    values.remove(key.field());
                    if (values.isEmpty()) properties.remove(key.behaviour());
                    if (properties.isEmpty()) source.remove("behaviourProperties");
                    overrides
                            .withObjectProperty(object.id())
                            .withObjectProperty(key.behaviour())
                            .put(key.field(), target);
                });
        for (int i = 0; i < object.children().size(); i++) {
            var child = (ObjectNode) source.path("children").get(i);
            extractReferenceOverrides(child, object.children().get(i), ids, overrides);
        }
    }

    ObjectNode linkOriginal(Prefab prefab, ObjectNode original) {
        var link = ProjectSceneFiles.JSON.createObjectNode();
        link.set("id", original.get("id"));
        link.set("name", original.get("name"));
        if (original.has("transform")) link.set("transform", original.get("transform"));
        link.put("prefab", prefab.id().toString());
        if (!original.path("children").isEmpty())
            preserveIds(original, link.putObject("prefabIds"));
        return link;
    }

    private static void preserveIds(JsonNode parent, ObjectNode ids) {
        for (var child : parent.path("children")) {
            ids.set(child.get("id").textValue(), child.get("id"));
            preserveIds(child, ids);
        }
    }

    GameObject instantiate(JsonNode entry, Set<String> arenaIds, BehaviourSchemas schemas) {
        String instanceId = entry.path("id").textValue();
        if (instanceId == null || instanceId.isBlank())
            throw new IllegalArgumentException("Expected a prefab instance id");
        if (!entry.path("prefab").isTextual()
                || entry.has("children")
                || entry.has("behaviours")
                || entry.has("behaviourProperties"))
            throw new IllegalArgumentException("Invalid prefab instance " + entry.path("id"));
        var mapped = entry.path("prefabIds");
        if (!mapped.isMissingNode() && !mapped.isObject())
            throw new IllegalArgumentException("Invalid prefab child IDs");
        var source = source(UUID.fromString(entry.get("prefab").textValue()), schemas);
        return instanceNode(source, source.root(), entry, arenaIds, schemas);
    }

    private static GameObject instanceNode(
            Source source,
            GameObject node,
            JsonNode entry,
            Set<String> arenaIds,
            BehaviourSchemas schemas) {
        boolean root = node == source.root();
        String instanceId = entry.path("id").textValue();
        String id = occurrenceId(source, entry, node.id());
        if (!arenaIds.add(id)) throw new IllegalArgumentException("Duplicate GameObject id: " + id);
        var removals = removedBehaviours(entry, node.id());
        var active = new ArrayList<>(node.behaviours());
        active.removeAll(removals);
        var issues =
                new ArrayList<>(
                        node.issues().stream()
                                .filter(issue -> !removals.contains(issue.key().behaviour()))
                                .toList());
        var fields =
                PrefabFieldOverrides.resolve(entry, node.id(), node.properties(), removals, issues);
        var byNode = entry.path("addedBehaviours");
        var local = byNode.path(node.id());
        if ((!byNode.isMissingNode() && !byNode.isObject())
                || (!local.isMissingNode() && !local.isObject()))
            throw new IllegalArgumentException(
                    "Expected added behaviours by source node on " + instanceId);
        schemas.resetIssues(local);
        var additions = ProjectSceneFiles.behaviours(local);
        var visible = additions.stream().filter(type -> !node.behaviours().contains(type)).toList();
        active.addAll(visible);
        fields.putAll(schemas.properties(visible, local));
        var references =
                PrefabFieldOverrides.resolveReferences(
                        entry,
                        node.id(),
                        node.references(),
                        removals,
                        target ->
                                target.objectId() == null
                                        ? target
                                        : new BehaviourReferenceTarget(
                                                occurrenceId(source, entry, target.objectId())),
                        issues);
        references.putAll(schemas.references(visible, local));
        var vectors =
                PrefabFieldOverrides.resolveVectors(
                        entry, node.id(), node.vectors(), removals, issues);
        vectors.putAll(schemas.vectors(visible, local));
        var positions = entry.path("positionOverrides");
        if (!positions.isMissingNode() && !positions.isObject())
            throw new IllegalArgumentException(
                    "Expected positionOverrides object on " + instanceId);
        var position = positions.path(node.id());
        if (!position.isMissingNode() && (!position.isObject() || root))
            throw new IllegalArgumentException("Invalid prefab position override on " + node.id());
        var transformNode = ProjectSceneFiles.JSON.createObjectNode();
        if (!position.isMissingNode()) transformNode.set("transform", position);
        return new GameObject(
                id,
                root ? entry.path("name").textValue() : node.name(),
                root
                        ? ProjectSceneFiles.transform(entry)
                        : position.isMissingNode()
                                ? node.transform()
                                : ProjectSceneFiles.transform(transformNode),
                active,
                node.children().stream()
                        .map(child -> instanceNode(source, child, entry, arenaIds, schemas))
                        .toList(),
                fields,
                new PrefabLink(source.asset(), node.id(), instanceId, root),
                node.behaviours(),
                additions,
                references,
                vectors,
                Stream.concat(issues.stream(), schemas.issues(local, visible).stream()).toList(),
                root
                        ? null
                        : new EditorScene.PositionInheritance(
                                node.transform(), !position.isMissingNode()));
    }

    private static String occurrenceId(Source source, JsonNode entry, String sourceId) {
        String instanceId = entry.path("id").textValue();
        if (source.root().id().equals(sourceId)) return instanceId;
        var mapped = entry.path("prefabIds").get(sourceId);
        return mapped == null
                ? UUID.nameUUIDFromBytes(
                                (instanceId.length() + ":" + instanceId + sourceId)
                                        .getBytes(StandardCharsets.UTF_8))
                        .toString()
                : mapped.textValue();
    }

    private static Set<String> removedBehaviours(JsonNode entry, String sourceId) {
        var byNode = entry.path("removedBehaviours");
        if (byNode.isMissingNode()) return Set.of();
        if (!byNode.isObject())
            throw new IllegalArgumentException("Expected removedBehaviours object");
        var types = byNode.path(sourceId);
        if (types.isMissingNode()) return Set.of();
        if (!types.isArray())
            throw new IllegalArgumentException("Expected removed behaviour list on " + sourceId);
        var removed = new LinkedHashSet<String>();
        for (var type : types) {
            if (!type.isTextual() || type.textValue().isBlank() || !removed.add(type.textValue()))
                throw new IllegalArgumentException("Invalid removed behaviour on " + sourceId);
        }
        return removed;
    }

    static void setRemoved(ObjectNode entry, String sourceId, String behaviour, boolean remove) {
        var removed = new LinkedHashSet<>(removedBehaviours(entry, sourceId));
        if (remove) removed.add(behaviour);
        else removed.remove(behaviour);
        var nodes = entry.withObjectProperty("removedBehaviours");
        if (removed.isEmpty()) nodes.remove(sourceId);
        else {
            var types = nodes.putArray(sourceId);
            removed.forEach(types::add);
        }
        if (nodes.isEmpty()) entry.remove("removedBehaviours");
        PrefabFieldOverrides.clearBehaviour(entry, sourceId, behaviour);
    }
}
