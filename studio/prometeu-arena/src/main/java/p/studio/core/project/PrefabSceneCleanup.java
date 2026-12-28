package p.studio.core.project;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import p.studio.api.project.EditorScene.GameObject;

/** Keeps instance metadata and prefab-source history together when source nodes are removed. */
final class PrefabSceneCleanup {
    private static final List<String> BY_SOURCE =
            List.of(
                    "positionOverrides",
                    "fieldOverrides",
                    "removedBehaviours",
                    "addedBehaviours",
                    "prefabIds");

    static final class Changes {
        Map<String, String> before = Map.of();
        Map<String, String> after = Map.of();
    }

    private static final ThreadLocal<Changes> RECORDING = new ThreadLocal<>();

    static Changes begin() {
        var changes = new Changes();
        if (RECORDING.get() != null)
            throw new IllegalStateException("Nested document history operation");
        RECORDING.set(changes);
        return changes;
    }

    static void end() {
        RECORDING.remove();
    }

    private PrefabSceneCleanup() {}

    static Map<String, String> snapshot(Path prefab) {
        var directory = prefab.getParent().resolveSibling("scenes");
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) return Map.of();
        if (Files.isSymbolicLink(directory))
            throw new IllegalArgumentException("Invalid Scenes directory");
        try (var files = Files.list(directory)) {
            var result = new LinkedHashMap<String, String>();
            for (var file :
                    files.filter(p -> p.getFileName().toString().endsWith(".json"))
                            .filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                            .sorted()
                            .toList()) {
                result.put(file.getFileName().toString(), Files.readString(file));
            }
            return result;
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    static List<GameObject> remove(
            ProjectSceneFiles.SceneFile source, String id, Supplier<List<GameObject>> remove) {
        synchronized (ProjectSceneFiles.class) {
            var path = source.path();
            var sourceDocument = ProjectSceneFiles.readDocument(path);
            var node = find(sourceDocument.path("gameObjects"), id);
            if (node == null) throw new IllegalArgumentException("Unavailable GameObject: " + id);
            if (sourceDocument.path("gameObjects").get(0) == node)
                throw new IllegalArgumentException("Cannot remove the prefab root");
            var ids = new HashSet<String>();
            collect(node, ids);
            var before = snapshot(path);
            var after = new LinkedHashMap<String, String>();
            var old = new LinkedHashMap<String, String>();
            var prefabId = path.getFileName().toString().replaceFirst("\\.json$", "");
            try {
                for (var entry : before.entrySet()) {
                    var data = ProjectSceneFiles.JSON.readTree(entry.getValue());
                    if (!(data instanceof ObjectNode document)
                            || !document.path("gameObjects").isArray())
                        throw new IllegalArgumentException(
                                "Expected a gameObjects array in " + entry.getKey());
                    if (clean(document.path("gameObjects"), prefabId, ids)) {
                        old.put(entry.getKey(), entry.getValue());
                        after.put(
                                entry.getKey(),
                                ProjectSceneFiles.JSON
                                        .writerWithDefaultPrettyPrinter()
                                        .writeValueAsString(document));
                    }
                }
                check(path, old);
                var sourceBefore = Files.readString(path);
                var result = remove.get();
                var sourceAfter = Files.readString(path);
                try {
                    replace(path, old, after);
                } catch (RuntimeException failure) {
                    try {
                        replaceFile(path, sourceAfter, sourceBefore);
                    } catch (RuntimeException rollback) {
                        failure.addSuppressed(rollback);
                    }
                    throw failure;
                }
                var changes = RECORDING.get();
                if (changes != null) {
                    changes.before = old;
                    changes.after = after;
                }
                return result;
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }
    }

    private static JsonNode find(JsonNode nodes, String id) {
        for (var node : nodes) {
            if (id.equals(node.path("id").asText())) return node;
            var found = find(node.path("children"), id);
            if (found != null) return found;
        }
        return null;
    }

    private static void collect(JsonNode node, Set<String> ids) {
        ids.add(node.path("id").asText());
        for (var child : node.path("children")) collect(child, ids);
    }

    private static boolean clean(JsonNode nodes, String prefab, Set<String> ids) {
        boolean changed = false;
        for (var node : nodes) {
            if (node instanceof ObjectNode object
                    && prefab.equalsIgnoreCase(object.path("prefab").asText())) {
                for (String key : BY_SOURCE) {
                    if (object.get(key) instanceof ObjectNode entries) {
                        for (var id : ids) if (entries.remove(id) != null) changed = true;
                        if (entries.isEmpty()) object.remove(key);
                    }
                }
            }
            changed |= clean(node.path("children"), prefab, ids);
        }
        return changed;
    }

    static void check(Path prefab, Map<String, String> expected) {
        var directory = prefab.getParent().resolveSibling("scenes");
        for (var entry : expected.entrySet()) {
            var path = directory.resolve(entry.getKey());
            try {
                if (Files.isSymbolicLink(directory)
                        || Files.isSymbolicLink(path)
                        || !Files.readString(path).equals(entry.getValue()))
                    throw new IllegalStateException(
                            "Scene changed since the prefab edit: " + entry.getKey());
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }
    }

    static void replace(Path prefab, Map<String, String> expected, Map<String, String> target) {
        check(prefab, expected);
        var directory = prefab.getParent().resolveSibling("scenes");
        var written = new ArrayList<String>();
        try {
            for (var entry : expected.entrySet()) {
                replaceFile(
                        directory.resolve(entry.getKey()),
                        entry.getValue(),
                        target.get(entry.getKey()));
                written.add(entry.getKey());
            }
        } catch (RuntimeException failure) {
            for (int i = written.size() - 1; i >= 0; i--) {
                var name = written.get(i);
                try {
                    replaceFile(directory.resolve(name), target.get(name), expected.get(name));
                } catch (RuntimeException rollback) {
                    failure.addSuppressed(rollback);
                }
            }
            throw failure;
        }
    }

    private static void replaceFile(Path path, String expected, String target) {
        try {
            if (Files.isSymbolicLink(path.getParent())
                    || Files.isSymbolicLink(path)
                    || !Files.readString(path).equals(expected))
                throw new IllegalStateException("Authoring file changed: " + path);
            var temp = Files.createTempFile(path.getParent(), ".prefab-cleanup-", ".tmp");
            try {
                Files.writeString(temp, target);
                if (!Files.readString(path).equals(expected))
                    throw new IllegalStateException("Authoring file changed: " + path);
                try {
                    Files.move(
                            temp,
                            path,
                            StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException unsupported) {
                    Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
