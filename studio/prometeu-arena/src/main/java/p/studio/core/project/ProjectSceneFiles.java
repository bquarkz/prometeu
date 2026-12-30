package p.studio.core.project;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import p.studio.api.project.ArenaBehaviourProvider;
import p.studio.api.project.EditorScene;
import p.studio.api.project.EditorScene.GameObject;
import p.studio.api.project.EditorScene.PropertyKey;
import p.studio.api.project.EditorScene.Transform;
import p.studio.api.project.GameObjectDocument;
import p.studio.api.project.SceneStorage;
import p.studio.api.project.SceneTilemap;

public final class ProjectSceneFiles {
    static final ObjectMapper JSON = new ObjectMapper();

    private ProjectSceneFiles() {}

    public static EditorScene create(Path projectRoot, String name) {
        return create(projectRoot, name, BehaviourSchemas.MANIFEST_LANGUAGE);
    }

    public static EditorScene create(
            Path projectRoot, String name, ArenaBehaviourProvider provider) {
        return create(projectRoot, name, BehaviourSchemas.forProvider(provider));
    }

    private static synchronized EditorScene create(
            Path projectRoot, String name, BehaviourSchemas.Source schemas) {
        String stem = name.strip();
        if (stem.isEmpty()
                || stem.startsWith(".")
                || stem.matches(".*[\\\\/:*?\"<>|].*")
                || stem.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("Invalid Scene filename");
        var directory = projectRoot.resolve("scenes");
        var file = new SceneFile(directory.resolve(stem + ".json"), schemas);
        try {
            if (Files.isSymbolicLink(directory)) throw new IOException("Invalid Scenes directory");
            Files.createDirectories(directory);
            var document = JSON.createObjectNode();
            document.putArray("gameObjects");
            publish(file.path(), document, false);
            return file;
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    static void publish(Path path, ObjectNode document, boolean replace) throws IOException {
        SceneFile.migrateUI(document.path("ui"));
        Path temp = Files.createTempFile(path.getParent(), ".scene-", ".tmp");
        try {
            JSON.writerWithDefaultPrettyPrinter().writeValue(temp.toFile(), document);
            if (!replace) {
                Files.move(temp, path);
                return;
            }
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
    }

    public static List<EditorScene> list(Path projectRoot) {
        return list(projectRoot, BehaviourSchemas.MANIFEST_LANGUAGE);
    }

    public static List<EditorScene> list(Path projectRoot, ArenaBehaviourProvider provider) {
        return list(projectRoot, BehaviourSchemas.forProvider(provider));
    }

    public static List<EditorScene> listWithSchemas(
            Path projectRoot, Map<String, ArenaBehaviourProvider.Schema> schemas) {
        var captured = Map.copyOf(schemas);
        return list(projectRoot, (project, descriptor) -> captured);
    }

    /** Construct read-only Scene views over a build's captured authoring contents. */
    public static List<EditorScene> capturedWithSchemas(
            Path projectRoot,
            Map<String, ArenaBehaviourProvider.Schema> schemas,
            Map<Path, String> capturedScenes) {
        var capturedSchemas = Map.copyOf(schemas);
        return captured(projectRoot, (project, descriptor) -> capturedSchemas, capturedScenes);
    }

    public static List<EditorScene> captured(
            Path projectRoot, ArenaBehaviourProvider provider, Map<Path, String> capturedScenes) {
        return captured(projectRoot, BehaviourSchemas.forProvider(provider), capturedScenes);
    }

    private static List<EditorScene> captured(
            Path projectRoot, BehaviourSchemas.Source source, Map<Path, String> capturedScenes) {
        return capturedScenes.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .<EditorScene>map(entry -> {
                    var relative = entry.getKey();
                    if (relative.isAbsolute()
                            || relative.getNameCount() != 2
                            || !relative.getName(0).toString().equals("scenes")
                            || !relative.getFileName().toString().endsWith(".json")
                            || relative.getFileName().toString().startsWith("."))
                        throw new IllegalArgumentException(
                                "Invalid captured Scene path: " + relative);
                    var contents = Objects.requireNonNull(entry.getValue());
                    return new SceneFile(
                            projectRoot.resolve(relative),
                            source,
                            new SceneStorage() {
                                @Override
                                public String read() {
                                    return contents;
                                }

                                @Override
                                public void replace(String expected, String replacement) {
                                    throw new UnsupportedOperationException(
                                            "Captured Scene is read-only");
                                }
                            });
                })
                .toList();
    }

    private static List<EditorScene> list(Path projectRoot, BehaviourSchemas.Source schemas) {
        Path directory = projectRoot.resolve("scenes");
        try (var entries = Files.list(directory)) {
            return entries.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                    .filter(path ->
                            !path.getFileName().toString().startsWith(".")
                                    && path.getFileName().toString().endsWith(".json"))
                    .sorted()
                    .<EditorScene>map(path -> new SceneFile(path, schemas))
                    .toList();
        } catch (NoSuchFileException absent) {
            return List.of();
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /** Binds an existing project Scene to a session-owned conditional content authority. */
    public static EditorScene withStorage(EditorScene scene, SceneStorage storage) {
        if (!(scene instanceof SceneFile file))
            throw new IllegalArgumentException("Expected a project Scene");
        if (file.path().getParent() == null
                || !file.path().getParent().getFileName().toString().equals("scenes"))
            throw new IllegalArgumentException("Expected a Scene in the scenes directory");
        return new SceneFile(file.path(), file.schemaSource(), Objects.requireNonNull(storage));
    }

    record SceneFile(
            Path path,
            BehaviourSchemas.Source schemaSource,
            SceneStorage storage,
            p.studio.api.project.PrefabSceneCoordinator coordinator)
            implements EditorScene {
        SceneFile(Path path, BehaviourSchemas.Source schemaSource, SceneStorage storage) {
            this(path, schemaSource, storage, null);
        }

        @Override
        public p.studio.api.project.DocumentHistory history() {
            return storage == null ? EditorScene.super.history() : storage.history(this);
        }

        SceneFile(Path path, BehaviourSchemas.Source schemaSource) {
            this(path, schemaSource, null, null);
        }

        private record EditDocument(String before, ObjectNode value) {}

        private EditDocument forEdit() throws IOException {
            if (storage == null) return new EditDocument(null, readDocument(path));
            var before = storage.read();
            var parsed = JSON.readTree(before);
            if (!(parsed instanceof ObjectNode root) || !root.path("gameObjects").isArray())
                throw new InvalidDocument("Expected a gameObjects array in " + path);
            return new EditDocument(before, root);
        }

        private void publishEdit(EditDocument edit) throws IOException {
            if (storage == null) {
                publish(path, edit.value(), true);
                return;
            }
            SceneFile.migrateUI(edit.value().path("ui"));
            storage.replace(
                    edit.before(),
                    JSON.writerWithDefaultPrettyPrinter().writeValueAsString(edit.value()));
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof SceneFile arena && path.equals(arena.path);
        }

        @Override
        public int hashCode() {
            return path.hashCode();
        }

        @Override
        public String name() {
            String filename = path.getFileName().toString();
            return filename.substring(0, filename.length() - ".json".length());
        }

        private ObjectNode read() {
            if (storage == null) return readDocument(path);
            try {
                return forEdit().value();
            } catch (IOException failure) {
                throw new UncheckedIOException("Reading " + path, failure);
            }
        }

        private BehaviourSchemas schemas() {
            return new BehaviourSchemas(
                    path.toAbsolutePath().getParent().getParent(), JSON, schemaSource);
        }

        private ProjectPrefabs library() {
            return new ProjectPrefabs(path.getParent().resolveSibling("prefabs"));
        }

        private Revision revision() {
            if (Files.isSymbolicLink(path.getParent()) || Files.isSymbolicLink(path))
                throw new IllegalArgumentException("Invalid authoring path " + path);
            try {
                var contents = storage == null ? Files.readString(path) : storage.read();
                var document = JSON.readTree(contents);
                if (!(document instanceof ObjectNode root) || !root.path("gameObjects").isArray())
                    throw new IllegalArgumentException("Expected a gameObjects array in " + path);
                var resolved =
                        objects(root.get("gameObjects"), new HashSet<>(), schemas(), library());
                return new Revision(contents, resolved);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }

        @Override
        public RecordedChange recordChange(
                java.util.function.Supplier<List<GameObject>> operation) {
            synchronized (ProjectSceneFiles.class) {
                var before = revision();
                var changes = PrefabSceneCleanup.begin();
                try {
                    operation.get();
                    return new RecordedChange(before, revision(), changes.before, changes.after);
                } catch (RuntimeException failure) {
                    Revision after;
                    try {
                        after = revision();
                    } catch (RuntimeException unavailable) {
                        failure.addSuppressed(unavailable);
                        throw failure;
                    }
                    if (!before.equals(after))
                        throw new GameObjectDocument.InterruptedChange(
                                new RecordedChange(before, after, changes.before, changes.after),
                                failure);
                    throw failure;
                } finally {
                    PrefabSceneCleanup.end();
                }
            }
        }

        @Override
        public boolean isCurrentRevision(Revision expected) {
            synchronized (ProjectSceneFiles.class) {
                return revision().equals(expected);
            }
        }

        @Override
        public boolean isTilemapTransition(
                RecordedChange change,
                List<SceneTilemap> expected,
                List<SceneTilemap> replacement) {
            if (!change.beforeScenes().isEmpty() || !change.afterScenes().isEmpty()) return false;
            try {
                var before = JSON.readTree(change.before().contents());
                var after = JSON.readTree(change.after().contents());
                if (!(before instanceof ObjectNode oldRoot)
                        || !(after instanceof ObjectNode newRoot)) return false;
                if (!authoredTilemaps(oldRoot).equals(expected)
                        || !authoredTilemaps(newRoot).equals(replacement)) return false;
                oldRoot.remove("authoredTilemaps");
                newRoot.remove("authoredTilemaps");
                return oldRoot.equals(newRoot)
                        && change.before().resolved().equals(change.after().resolved());
            } catch (IOException | RuntimeException invalid) {
                return false;
            }
        }

        @Override
        public boolean isPositionTransition(RecordedChange change, List<PositionChange> positions) {
            if (!change.beforeScenes().isEmpty()
                    || !change.afterScenes().isEmpty()
                    || positions == null
                    || positions.isEmpty()) return false;
            try {
                var before = JSON.readTree(change.before().contents());
                var after = JSON.readTree(change.after().contents());
                if (!(before instanceof ObjectNode oldRoot)
                        || !(after instanceof ObjectNode newRoot)
                        || !(oldRoot.get("gameObjects") instanceof ArrayNode roots)) return false;
                applyPositionChanges(roots, change.before().resolved(), positions);
                migrateUI(oldRoot.path("ui"));
                return oldRoot.equals(newRoot);
            } catch (IOException | RuntimeException invalid) {
                return false;
            }
        }

        @Override
        public void restoreChange(RecordedChange change, boolean undo) {
            if (coordinator != null) {
                coordinator.execute(() -> {
                    restoreChangeUncoordinated(change, undo);
                    return null;
                });
                return;
            }
            restoreChangeUncoordinated(change, undo);
        }

        private void restoreChangeUncoordinated(RecordedChange change, boolean undo) {
            synchronized (ProjectSceneFiles.class) {
                var expected = undo ? change.after() : change.before();
                var target = undo ? change.before() : change.after();
                var oldScenes = undo ? change.afterScenes() : change.beforeScenes();
                var newScenes = undo ? change.beforeScenes() : change.afterScenes();
                if (storage != null && (!oldScenes.isEmpty() || !newScenes.isEmpty()))
                    throw new IllegalStateException(
                            "Cross-document Scene history requires coordinated publication");
                PrefabSceneCleanup.check(path, oldScenes);
                restoreRevision(expected, target);
                try {
                    PrefabSceneCleanup.replace(path, oldScenes, newScenes);
                } catch (RuntimeException failure) {
                    try {
                        restoreRevision(target, expected);
                    } catch (RuntimeException rollback) {
                        failure.addSuppressed(rollback);
                    }
                    throw failure;
                }
            }
        }

        @Override
        public void restoreRevision(Revision expected, Revision target) {
            synchronized (ProjectSceneFiles.class) {
                if (!revision().equals(expected))
                    throw new IllegalStateException(
                            "Scene or prefab source changed since the edit");
                try {
                    var document = JSON.readTree(target.contents());
                    if (!(document instanceof ObjectNode root)
                            || !root.path("gameObjects").isArray())
                        throw new IllegalArgumentException("Invalid history revision");
                    var resolved =
                            objects(root.get("gameObjects"), new HashSet<>(), schemas(), library());
                    if (!resolved.equals(target.resolved()))
                        throw new IllegalStateException(
                                "Prefab source or behaviour schema changed since the edit");
                    if (storage != null) {
                        storage.replace(expected.contents(), target.contents());
                        return;
                    }
                    var temp = Files.createTempFile(path.getParent(), ".scene-history-", ".tmp");
                    try {
                        Files.writeString(temp, target.contents());
                        if (!revision().equals(expected))
                            throw new IllegalStateException(
                                    "Scene or prefab source changed during undo");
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

        private static List<Bank> banks(ObjectNode document) {
            var data = document.get("banks");
            if (data == null) return List.of();
            if (!data.isArray()) throw new IllegalArgumentException("Expected Arena banks array");
            var result = new ArrayList<Bank>();
            for (var bank : data) {
                var slot = bank.path("slot");
                if (!slot.isIntegralNumber() || !slot.canConvertToInt())
                    throw new IllegalArgumentException("Invalid Arena bank slot");
                if (bank.has("bank_uuid")) {
                    if (bank.has("tilemap_uuid") || bank.has("asset"))
                        throw new IllegalArgumentException("Expected one bank reference");
                    result.add(
                            new Bank(
                                    null,
                                    null,
                                    java.util.UUID.fromString(bank.path("bank_uuid").asText()),
                                    slot.intValue()));
                } else if (bank.has("tilemap_uuid")) {
                    var value = bank.path("tilemap_uuid").textValue();
                    if (bank.has("asset") || value == null)
                        throw new IllegalArgumentException(
                                "Expected a single tilemap_uuid for Arena bank slot " + slot);
                    var uuid = java.util.UUID.fromString(value);
                    if (!uuid.toString().equalsIgnoreCase(value))
                        throw new IllegalArgumentException("Invalid tilemap_uuid: " + value);
                    result.add(new Bank(null, uuid, slot.intValue()));
                } else {
                    result.add(new Bank(bank.path("asset").textValue(), slot.intValue()));
                }
            }
            return List.copyOf(result);
        }

        private static boolean autoEnter(ObjectNode document) {
            var mode = document.get("autoEnter");
            if (mode == null) return true;
            if (!mode.isBoolean())
                throw new IllegalArgumentException("Expected a boolean autoEnter");
            return mode.booleanValue();
        }

        private static List<TilemapBinding> tilemaps(ObjectNode document) {
            var data = document.get("tilemaps");
            if (data == null) return List.of();
            if (!data.isArray()) throw new IllegalArgumentException("Expected tilemaps array");
            var result = new ArrayList<TilemapBinding>();
            for (var entry : data) {
                var slot = entry.path("slot");
                var layer = entry.path("layer");
                var x = entry.path("x");
                var y = entry.path("y");
                if (!slot.isIntegralNumber()
                        || !slot.canConvertToInt()
                        || !layer.isIntegralNumber()
                        || !layer.canConvertToInt()
                        || !x.isIntegralNumber()
                        || !x.canConvertToInt()
                        || !y.isIntegralNumber()
                        || !y.canConvertToInt())
                    throw new IllegalArgumentException("Invalid tilemap binding");
                result.add(
                        new TilemapBinding(
                                slot.intValue(), layer.intValue(), x.intValue(), y.intValue()));
            }
            return List.copyOf(result);
        }

        private static List<SceneTilemap> authoredTilemaps(ObjectNode document) {
            var value = document.get("authoredTilemaps");
            if (value == null) return List.of();
            if (!value.isArray())
                throw new IllegalArgumentException("Expected authoredTilemaps array");
            var maps = new ArrayList<SceneTilemap>();
            try {
                for (var entry : value) maps.add(JSON.treeToValue(entry, SceneTilemap.class));
            } catch (JsonProcessingException failure) {
                throw new IllegalArgumentException("Invalid authored tilemap", failure);
            }
            validateTilemaps(maps);
            return List.copyOf(maps);
        }

        private static void validateTilemaps(List<SceneTilemap> maps) {
            var ids = new HashSet<java.util.UUID>();
            var layers = new HashSet<Integer>();
            for (var map : maps) {
                if (!ids.add(map.id()))
                    throw new IllegalArgumentException("Duplicate tilemap identity");
                if (!layers.add(map.layer()))
                    throw new IllegalArgumentException("Duplicate tilemap layer");
            }
            if (maps.size() > 8) throw new IllegalArgumentException("Too many tilemaps");
        }

        @Override
        public List<SceneTilemap> authoredTilemaps() {
            return authoredTilemaps(read());
        }

        @Override
        public List<GameObject> replaceTilemaps(
                List<SceneTilemap> expected, List<SceneTilemap> replacement) {
            synchronized (ProjectSceneFiles.class) {
                EditDocument edit;
                try {
                    edit = forEdit();
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
                var document = edit.value();
                if (!authoredTilemaps(document).equals(expected))
                    throw new IllegalStateException("Tilemaps changed since the edit");
                validateTilemaps(replacement);
                if (expected.equals(replacement)) return load();
                var maps = document.putArray("authoredTilemaps");
                for (var map : replacement) maps.add(JSON.valueToTree(map));
                try {
                    publishEdit(edit);
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
                return objects(document.get("gameObjects"), new HashSet<>(), schemas(), library());
            }
        }

        @Override
        public List<BankOption> bankOptions() {
            return ArenaBankOptions.read(path.getParent().getParent(), Set.of());
        }

        @Override
        public boolean autoEnter() {
            return autoEnter(read());
        }

        @Override
        public void setAutoEnter(boolean value) {
            synchronized (ProjectSceneFiles.class) {
                EditDocument edit;
                try {
                    edit = forEdit();
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
                var document = edit.value();
                document.put("autoEnter", value);
                try {
                    publishEdit(edit);
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
            }
        }

        @Override
        public List<GameObject> load() {
            if (path.getParent().endsWith("prefabs"))
                return List.of(
                        new ProjectPrefabs(path.getParent())
                                .source(java.util.UUID.fromString(name()), schemas())
                                .root());
            return objects(read().get("gameObjects"), new HashSet<>(), schemas(), library());
        }

        @Override
        public Composition composition() {
            var schemas = schemas();
            var document = read();
            var roots = objects(document.get("gameObjects"), new HashSet<>(), schemas, library());
            return new Composition(
                    new Arena(roots),
                    schemas.declarations(),
                    autoEnter(document),
                    banks(document),
                    ui(document),
                    tilemaps(document));
        }

        private static List<GameObjectUI> ui(ObjectNode document) {
            var value = document.get("ui");
            if (value == null) return List.of();
            if (!value.isArray())
                throw new IllegalArgumentException("Expected a UI component array");
            try {
                var compatible = value.deepCopy();
                migrateUI(compatible);
                var result =
                        JSON.convertValue(
                                compatible,
                                JSON.getTypeFactory()
                                        .constructCollectionType(List.class, GameObjectUI.class));
                @SuppressWarnings("unchecked")
                var components = (List<GameObjectUI>) result;
                validateUI(components, new HashSet<>());
                return List.copyOf(components);
            } catch (IllegalArgumentException failure) {
                throw new IllegalArgumentException("Invalid UI hierarchy", failure);
            }
        }

        private static void migrateUI(JsonNode components) {
            if (!components.isArray()) return;
            for (var component : components) {
                if (!(component instanceof ObjectNode node)) continue;
                var legacy = node.get("extensions");
                if (legacy != null) {
                    if (!legacy.isArray() || node.has("behaviours"))
                        throw new IllegalArgumentException(
                                "Invalid or conflicting legacy UI extensions");
                    var behaviours = node.putArray("behaviours");
                    for (int i = 0; i < legacy.size(); i++) {
                        var extension = legacy.get(i);
                        if (!extension.isObject()
                                || !"glyph".equals(extension.path("kind").asText())
                                || extension.size() != 2
                                || !extension.path("glyph").isObject())
                            throw new IllegalArgumentException("Invalid legacy UI extension");
                        String identity = node.path("id").asText() + ":glyph:" + i;
                        String id =
                                java.util
                                        .UUID
                                        .nameUUIDFromBytes(
                                                identity.getBytes(
                                                        java.nio.charset.StandardCharsets.UTF_8))
                                        .toString();
                        var attachment =
                                behaviours.addObject().put("id", id).put("type", "GlyphUI");
                        attachment.set("glyph", extension.get("glyph").deepCopy());
                    }
                    node.remove("extensions");
                }
                if (!node.has("behaviours")) node.putArray("behaviours");
                var behaviours = node.path("behaviours");
                if (behaviours.isArray())
                    for (var behaviour : behaviours) {
                        if (behaviour instanceof ObjectNode attachment
                                && "UIGlyph".equals(attachment.path("type").asText()))
                            attachment.put("type", "GlyphUI");
                        if (behaviour.path("glyph") instanceof ObjectNode glyph) {
                            glyph.remove("anchor");
                            glyph.remove("pivot");
                        }
                    }
                migrateUI(node.path("children"));
            }
        }

        private static void validateUI(List<GameObjectUI> components, Set<String> ids) {
            for (var component : components) {
                if (!ids.add(component.id()))
                    throw new IllegalArgumentException(
                            "Duplicate UI component id: " + component.id());
                validateUI(component.children(), ids);
            }
        }

        @Override
        public void setUI(List<GameObjectUI> components) {
            synchronized (ProjectSceneFiles.class) {
                validateUI(components, new HashSet<>());
                EditDocument edit;
                try {
                    edit = forEdit();
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
                var document = edit.value();
                document.set("ui", JSON.valueToTree(components));
                try {
                    publishEdit(edit);
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
            }
        }

        @Override
        public Map<String, p.studio.api.project.ArenaBehaviourProvider.Schema> behaviourCatalog() {
            return catalog(p.studio.api.project.ArenaBehaviourProvider.Domain.ARENA);
        }

        @Override
        public Map<String, p.studio.api.project.ArenaBehaviourProvider.Schema>
                uiBehaviourCatalog() {
            return catalog(p.studio.api.project.ArenaBehaviourProvider.Domain.UI);
        }

        private Map<String, p.studio.api.project.ArenaBehaviourProvider.Schema> catalog(
                p.studio.api.project.ArenaBehaviourProvider.Domain domain) {
            return schemas().declarations().entrySet().stream()
                    .filter(entry -> entry.getValue().domain() == domain)
                    .collect(
                            java.util.stream.Collectors.toUnmodifiableMap(
                                    Map.Entry::getKey, Map.Entry::getValue));
        }

        @Override
        public List<Prefab> prefabs() {
            return library().list();
        }

        @Override
        public GameObject loadPrefab(Prefab prefab) {
            return library().source(prefab.id(), schemas()).root();
        }

        @Override
        public void editPrefab(
                Prefab prefab,
                GameObject previous,
                String name,
                Transform transform,
                Map<PropertyKey, Integer> changes) {
            new SceneFile(library().path(prefab.id()), schemaSource)
                    .edit(previous, name, transform, changes);
        }

        @Override
        public List<GameObject> createPrefab(String objectId, String name) {
            synchronized (ProjectSceneFiles.class) {
                var library = library();
                final EditDocument edit;
                try {
                    edit = forEdit();
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
                var document = edit.value();
                var roots = document.withArray("gameObjects");
                var schemas = schemas();
                var before = objects(roots, new HashSet<>(), schemas, library);
                var local = locate(roots, objectId);
                var overrides = JSON.createObjectNode();
                var prefab =
                        library.extract(
                                name,
                                local.node(),
                                requireObject(before, objectId),
                                overrides,
                                schemas);
                boolean accepted = false;
                try {
                    var link = library.linkOriginal(prefab, local.node());
                    if (!overrides.isEmpty()) link.set("fieldOverrides", overrides);
                    local.siblings().set(local.index(), link);
                    var result = objects(roots, new HashSet<>(), schemas, library);
                    publishEdit(edit);
                    accepted = true;
                    return result;
                } catch (RuntimeException | IOException failure) {
                    if (!accepted) {
                        try {
                            Files.delete(library.path(prefab.id()));
                        } catch (IOException cleanup) {
                            failure.addSuppressed(cleanup);
                        }
                    }
                    if (failure instanceof IOException io) throw new UncheckedIOException(io);
                    throw (RuntimeException) failure;
                }
            }
        }

        @Override
        public List<GameObject> instantiatePrefab(
                String parentId, String instanceId, Prefab prefab) {
            return mutate(
                    this,
                    (roots, schemas, before) -> {
                        var source = library().source(prefab.id(), schemas);
                        var siblings =
                                parentId == null
                                        ? roots
                                        : localChildren(locate(roots, parentId).node());
                        siblings.addObject()
                                .put("id", instanceId)
                                .put("name", source.root().name())
                                .put("prefab", prefab.id().toString());
                    });
        }

        @Override
        public GameObject attachToPrefab(Prefab prefab, String sourceId, String behaviour) {
            return new SceneFile(library().path(prefab.id()), schemaSource)
                    .attach(sourceId, behaviour)
                    .getFirst();
        }

        @Override
        public List<GameObject> attach(String objectId, String behaviour) {
            return mutate(
                    this,
                    (roots, schemas, before) -> {
                        if (!catalog(p.studio.api.project.ArenaBehaviourProvider.Domain.ARENA)
                                .containsKey(behaviour))
                            throw new IllegalArgumentException("Unknown behaviour " + behaviour);
                        var object = requireObject(before, objectId);
                        if (object.hasAttachment(behaviour))
                            throw new IllegalStateException(
                                    "Behaviour already attached: " + behaviour);
                        var link = object.prefab();
                        var node =
                                link == null
                                        ? locate(roots, objectId).node()
                                        : additions(roots, link);
                        node.withArray("behaviours").add(behaviour);
                    });
        }

        private static ObjectNode additions(ArrayNode roots, PrefabLink link) {
            return locate(roots, link.instanceId())
                    .node()
                    .withObjectProperty("addedBehaviours")
                    .withObjectProperty(link.sourceId());
        }

        private static GameObject requireObject(List<GameObject> roots, String id) {
            var object = findObject(roots, id);
            if (object == null) throw new IllegalArgumentException("Unavailable GameObject: " + id);
            return object;
        }

        @Override
        public List<GameObject> moveBehaviour(GameObject previous, String behaviour, int offset) {
            Objects.requireNonNull(previous);
            Objects.requireNonNull(behaviour);
            return mutate(
                    this,
                    (roots, schemas, before) -> {
                        var current = requireObject(before, previous.id());
                        if (!Objects.equals(current.prefab(), previous.prefab())
                                || !current.declaredBehaviours()
                                        .equals(previous.declaredBehaviours())
                                || !current.instanceBehaviours()
                                        .equals(previous.instanceBehaviours())) {
                            throw new IllegalStateException(
                                    "Behaviour order changed since inspection");
                        }
                        var link = current.prefab();
                        var node =
                                link == null
                                        ? locate(roots, current.id()).node()
                                        : additions(roots, link);
                        var names = behaviours(node);
                        int from = names.indexOf(behaviour);
                        long destination = (long) from + offset;
                        if (from < 0
                                || offset == 0
                                || destination < 0
                                || destination >= names.size()) {
                            throw new IllegalArgumentException(
                                    "Invalid behaviour move: " + behaviour);
                        }
                        var types = (ArrayNode) node.get("behaviours");
                        var item = types.remove(from);
                        types.insert((int) destination, item);
                    });
        }

        @Override
        public List<GameObject> detach(String objectId, String behaviour) {
            return mutate(
                    this,
                    (roots, schemas, before) -> {
                        var object = requireObject(before, objectId);
                        var link = object.prefab();
                        if (link != null && !object.instanceBehaviours().contains(behaviour))
                            throw new IllegalArgumentException(
                                    "Expected a locally added behaviour: " + behaviour);
                        var node =
                                link == null
                                        ? locate(roots, objectId).node()
                                        : additions(roots, link);
                        int index = behaviours(node).indexOf(behaviour);
                        if (index < 0)
                            throw new IllegalStateException(
                                    "Behaviour is not locally attached: " + behaviour);
                        var types = (ArrayNode) node.get("behaviours");
                        types.remove(index);
                        if (types.isEmpty()) node.remove("behaviours");
                        if (node.get("behaviourProperties") instanceof ObjectNode properties) {
                            properties.remove(behaviour);
                            if (properties.isEmpty()) node.remove("behaviourProperties");
                        }
                        if (link != null && node.isEmpty()) {
                            var entry = locate(roots, link.instanceId()).node();
                            var byNode = (ObjectNode) entry.get("addedBehaviours");
                            byNode.remove(link.sourceId());
                            if (byNode.isEmpty()) entry.remove("addedBehaviours");
                        }
                    });
        }

        @Override
        public List<GameObject> setInheritedBehaviourRemoved(
                GameObject instance, String behaviour, boolean removed) {
            return mutate(
                    this,
                    (roots, schemas, before) -> {
                        var link = instance.prefab();
                        var current = findObject(before, instance.id());
                        if (link == null
                                || current == null
                                || !link.equals(current.prefab())
                                || !current.declaredBehaviours().contains(behaviour))
                            throw new IllegalArgumentException(
                                    "Expected an inherited behaviour: " + behaviour);
                        boolean alreadyRemoved = !current.behaviours().contains(behaviour);
                        if (removed != alreadyRemoved) {
                            var entry = locate(roots, link.instanceId()).node();
                            ProjectPrefabs.setRemoved(entry, link.sourceId(), behaviour, removed);
                        }
                    });
        }

        @Override
        public List<GameObject> add(String parentId, String id, String name) {
            return mutate(
                    this,
                    (roots, schemas, before) -> {
                        var siblings =
                                parentId == null
                                        ? roots
                                        : localChildren(locate(roots, parentId).node());
                        siblings.addObject().put("id", id).put("name", name.strip());
                    });
        }

        @Override
        public List<GameObject> remove(String id) {
            if (path.getParent().endsWith("prefabs"))
                return coordinator == null
                        ? removePrefabChild(id)
                        : coordinator.execute(() -> removePrefabChild(id));
            return mutate(
                    this,
                    (roots, schemas, before) -> {
                        var object = locate(roots, id);
                        object.siblings().remove(object.index());
                    });
        }

        private List<GameObject> removePrefabChild(String id) {
            return PrefabSceneCleanup.remove(
                    this,
                    id,
                    () ->
                            mutate(
                                    this,
                                    (roots, schemas, before) -> {
                                        var object = locate(roots, id);
                                        if (object.siblings() == roots)
                                            throw new IllegalArgumentException(
                                                    "Cannot remove the prefab root");
                                        object.siblings().remove(object.index());
                                    }));
        }

        @Override
        public boolean deleteIfEmpty() {
            synchronized (ProjectSceneFiles.class) {
                final EditDocument edit;
                try {
                    edit = forEdit();
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
                var document = edit.value();
                if (!document.get("gameObjects").isEmpty()
                        || !ui(document).isEmpty()
                        || !authoredTilemaps(document).isEmpty()) return false;
                try {
                    if (storage != null) {
                        storage.delete(edit.before());
                        return true;
                    }
                    Files.delete(path);
                    return true;
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
            }
        }

        @Override
        public List<GameObject> move(String id, String targetId, Placement placement) {
            return mutate(
                    this,
                    (roots, schemas, before) -> {
                        var source = locate(roots, id);
                        source.siblings().remove(source.index());
                        if (targetId == null && placement == Placement.CHILD) {
                            roots.add(source.node());
                            return;
                        }
                        // Removing the subtree first also makes every cyclic destination
                        // unreachable.
                        var target = locate(roots, targetId);
                        switch (placement) {
                            case CHILD -> localChildren(target.node()).add(source.node());
                            case BEFORE -> target.siblings().insert(target.index(), source.node());
                            case AFTER ->
                                    target.siblings().insert(target.index() + 1, source.node());
                        }
                    });
        }

        @Override
        public List<GameObject> repairField(
                GameObject previous,
                EditorScene.FieldIssue issue,
                String replacementJson,
                boolean reset) {
            return mutate(
                    this,
                    (roots, schemas, before) -> {
                        var current = requireObject(before, previous.id());
                        if (!Objects.equals(previous.prefab(), current.prefab())
                                || !current.issues().contains(issue))
                            throw new IllegalStateException(
                                    "Behaviour field or schema has changed on disk");
                        var key = issue.key();
                        var link = current.prefab();
                        ObjectNode values;
                        if (issue.override()) {
                            if (link == null)
                                throw new IllegalArgumentException("Expected prefab override");
                            values =
                                    locate(roots, link.instanceId())
                                            .node()
                                            .withObjectProperty("fieldOverrides")
                                            .withObjectProperty(link.sourceId())
                                            .withObjectProperty(key.behaviour());
                        } else {
                            if (link != null && !current.instanceOwns(key.behaviour()))
                                throw new IllegalArgumentException(
                                        "Edit inherited field in prefab source");
                            var node =
                                    link == null
                                            ? locate(roots, current.id()).node()
                                            : additions(roots, link);
                            values =
                                    node.withObjectProperty("behaviourProperties")
                                            .withObjectProperty(key.behaviour());
                        }
                        JsonNode old = values.get(key.field());
                        boolean legacyPivot =
                                old == null
                                        && key.behaviour().equals("SpriteRenderer")
                                        && key.field().equals("pivot")
                                        && (values.has("pivotX") || values.has("pivotY"));
                        if (legacyPivot) old = values;
                        if (old == null || !old.toString().equals(issue.savedJson()))
                            throw new IllegalStateException("Behaviour field has changed on disk");
                        if (reset) {
                            if (!issue.override())
                                throw new IllegalArgumentException("Expected prefab override");
                            if (!Objects.equals(
                                            previous.properties().get(key),
                                            current.properties().get(key))
                                    || !Objects.equals(
                                            previous.vectors().get(key), current.vectors().get(key))
                                    || !Objects.equals(
                                            previous.references().get(key),
                                            current.references().get(key)))
                                throw new IllegalStateException(
                                        "Inherited field has changed on disk");
                            if (current.issues().stream()
                                    .anyMatch(
                                            other -> !other.override() && other.key().equals(key)))
                                throw new IllegalArgumentException("Inherited value is invalid");
                            values.remove(key.field());
                            if (legacyPivot) {
                                values.remove("pivotX");
                                values.remove("pivotY");
                            }
                            var instance = locate(roots, link.instanceId()).node();
                            var allOverrides = (ObjectNode) instance.get("fieldOverrides");
                            var bySource = (ObjectNode) allOverrides.get(link.sourceId());
                            if (values.isEmpty()) bySource.remove(key.behaviour());
                            if (bySource.isEmpty()) allOverrides.remove(link.sourceId());
                            if (allOverrides.isEmpty()) instance.remove("fieldOverrides");
                            return;
                        }
                        final JsonNode replacement;
                        try {
                            replacement =
                                    JSON.reader()
                                            .with(
                                                    com.fasterxml.jackson.databind
                                                            .DeserializationFeature
                                                            .FAIL_ON_TRAILING_TOKENS)
                                            .readTree(replacementJson);
                        } catch (IOException failure) {
                            throw new IllegalArgumentException("Invalid JSON value", failure);
                        }
                        if (replacement == null)
                            throw new IllegalArgumentException("Expected a value");
                        if (current.properties().containsKey(key)) {
                            if (!replacement.isIntegralNumber() || !replacement.canConvertToInt())
                                throw new IllegalArgumentException("Expected integer");
                            current.properties().get(key).field().checked(replacement.intValue());
                        } else if (current.vectors().containsKey(key)) {
                            current.vectors()
                                    .get(key)
                                    .field()
                                    .checked(BehaviourSchemas.vector(replacement, key.toString()));
                        } else if (current.references().containsKey(key)) {
                            var field = current.references().get(key).field();
                            var target = BehaviourSchemas.referenceTarget(replacement, key, field);
                            if (!field.optional()
                                    && target.objectId() == null
                                    && target.bankId() == null)
                                throw new IllegalArgumentException("Expected a reference");
                            if (target.objectId() != null) {
                                var referenced = requireObject(before, target.objectId());
                                if (!referenced.behaviours().contains(field.targetType()))
                                    throw new IllegalArgumentException(
                                            "Target lacks " + field.targetType());
                            }
                            if (target.bankId() != null) {
                                var route = field.bankRoute();
                                var options =
                                        ArenaBankOptions.read(
                                                path.getParent().getParent(),
                                                Set.of(target.bankId()));
                                boolean exists =
                                        options.stream()
                                                .filter(bank ->
                                                        bank.id().equals(target.bankId())
                                                                && route.family.equals(
                                                                        bank.family()))
                                                .flatMap(bank -> bank.members().stream())
                                                .anyMatch(member ->
                                                        member.route().equals(route.route)
                                                                && member.id()
                                                                        .equals(target.memberId())
                                                                && (route
                                                                                != EditorScene
                                                                                        .BankRoute
                                                                                        .DATA
                                                                        || member.id()
                                                                                .equals(
                                                                                        field
                                                                                                .targetType())));
                                if (!exists)
                                    throw new IllegalArgumentException(
                                            "Unavailable " + route.route + " selection");
                            }
                        } else throw new IllegalStateException("Behaviour schema is unavailable");
                        values.set(key.field(), replacement);
                        if (legacyPivot) {
                            values.remove("pivotX");
                            values.remove("pivotY");
                        }
                    });
        }

        @Override
        public List<GameObject> movePositions(List<PositionChange> changes) {
            var requested = List.copyOf(changes);
            if (requested.isEmpty()) return load();
            return mutate(
                    this,
                    (roots, schemas, before) -> applyPositionChanges(roots, before, requested));
        }

        private static void applyPositionChanges(
                ArrayNode roots, List<GameObject> before, List<PositionChange> requested) {
            var ids = new HashSet<String>();
            for (var change : requested) {
                Objects.requireNonNull(change.previous());
                Objects.requireNonNull(change.position());
                if (!ids.add(change.previous().id()))
                    throw new IllegalArgumentException("Duplicate position target");
                var current = requireObject(before, change.previous().id());
                if (!Objects.equals(current.prefab(), change.previous().prefab())
                        || !Objects.equals(current.transform(), change.previous().transform())
                        || !Objects.equals(
                                current.positionInheritance(),
                                change.previous().positionInheritance()))
                    throw new IllegalStateException("GameObject position has changed on disk");
                if (change.ancestors() != null
                        && !matchesAncestors(before, current.id(), change.ancestors(), List.of()))
                    throw new IllegalStateException("GameObject ancestry has changed on disk");
                if (change.resetOverride()
                        && (current.positionInheritance() == null
                                || !current.positionInheritance().overridden()))
                    throw new IllegalArgumentException("Expected a prefab position override");
            }
            for (var change : requested) {
                var current = requireObject(before, change.previous().id());
                var link = current.prefab();
                var node = locate(roots, link == null ? current.id() : link.instanceId()).node();
                if (link != null && !link.root()) {
                    var overrides = node.withObjectProperty("positionOverrides");
                    if (change.resetOverride()) {
                        overrides.remove(link.sourceId());
                        if (overrides.isEmpty()) node.remove("positionOverrides");
                    } else {
                        overrides
                                .putObject(link.sourceId())
                                .put("x", change.position().x())
                                .put("y", change.position().y());
                    }
                } else {
                    var data = node.withObjectProperty("transform");
                    data.remove("x");
                    data.remove("y");
                    data.putObject("position")
                            .put("x", change.position().x())
                            .put("y", change.position().y());
                }
            }
        }

        @Override
        public List<GameObject> edit(
                GameObject previous,
                String name,
                Transform transform,
                Map<PropertyKey, Integer> changes,
                Set<PropertyKey> resets) {
            return edit(previous, name, transform, changes, Map.of(), resets);
        }

        @Override
        public List<GameObject> edit(
                GameObject previous,
                String name,
                Transform transform,
                Map<PropertyKey, Integer> changes,
                Map<PropertyKey, BehaviourReferenceTarget> referenceChanges,
                Set<PropertyKey> resets) {
            return edit(previous, name, transform, changes, referenceChanges, Map.of(), resets);
        }

        @Override
        public List<GameObject> edit(
                GameObject previous,
                String name,
                Transform transform,
                Map<PropertyKey, Integer> changes,
                Map<PropertyKey, BehaviourReferenceTarget> referenceChanges,
                Map<PropertyKey, EditorScene.Vector2> vectorChanges,
                Set<PropertyKey> resets) {
            return mutate(
                    this,
                    (roots, schemas, before) -> {
                        var current = findObject(before, previous.id());
                        if (current == null
                                || !Objects.equals(current.prefab(), previous.prefab())
                                || !previous.name().equals(current.name())
                                || !previous.transform().equals(current.transform())
                                || !Objects.equals(
                                        current.positionInheritance(),
                                        previous.positionInheritance()))
                            throw new IllegalStateException("GameObject has changed on disk");
                        var selectedBanks =
                                referenceChanges.values().stream()
                                        .map(BehaviourReferenceTarget::bankId)
                                        .filter(Objects::nonNull)
                                        .collect(java.util.stream.Collectors.toSet());
                        var options =
                                selectedBanks.isEmpty()
                                        ? List.<BankOption>of()
                                        : ArenaBankOptions.read(
                                                path.getParent().getParent(), selectedBanks);
                        referenceChanges.forEach((key, target) -> {
                            var property = current.references().get(key);
                            if (property == null)
                                throw new IllegalArgumentException(
                                        "Unknown behaviour reference " + key);
                            if (property.field().bankRoute() != null) {
                                var route = property.field().bankRoute();
                                if (target.objectId() != null
                                        || target.bankId() != null
                                                && options.stream()
                                                        .filter(b ->
                                                                b.id().equals(target.bankId())
                                                                        && route.family.equals(
                                                                                b.family()))
                                                        .flatMap(b -> b.members().stream())
                                                        .noneMatch(m ->
                                                                m.route().equals(route.route)
                                                                        && m.id().equals(
                                                                                        target
                                                                                                .memberId())
                                                                        && (route
                                                                                        != EditorScene
                                                                                                .BankRoute
                                                                                                .DATA
                                                                                || m.id().equals(
                                                                                                property.field()
                                                                                                        .targetType()))))
                                    throw new IllegalArgumentException(
                                            "Unavailable " + route.route + " selection for " + key);
                                return;
                            }
                            if (target.bankId() != null)
                                throw new IllegalArgumentException(
                                        "Expected a GameObject for " + key);
                            if (target.objectId() == null) return;
                            var referenced = requireObject(before, target.objectId());
                            if (!referenced.behaviours().contains(property.field().targetType()))
                                throw new IllegalArgumentException(
                                        "Target "
                                                + target.objectId()
                                                + " lacks "
                                                + property.field().targetType());
                        });
                        var link = current.prefab();
                        var node =
                                locate(roots, link == null ? current.id() : link.instanceId())
                                        .node();
                        if (link == null) {
                            if (!resets.isEmpty())
                                throw new IllegalArgumentException(
                                        "Expected a prefab instance for field reset");
                            schemas.edit(
                                    node, previous, behaviours(node), changes, referenceChanges);
                            schemas.editVectors(node, previous, behaviours(node), vectorChanges);
                        } else {
                            var inheritedChanges = new LinkedHashMap<PropertyKey, Integer>();
                            var localChanges = new LinkedHashMap<PropertyKey, Integer>();
                            partitionChanges(
                                    previous, current, changes, inheritedChanges, localChanges);
                            var inheritedReferences =
                                    new LinkedHashMap<PropertyKey, BehaviourReferenceTarget>();
                            var localReferences =
                                    new LinkedHashMap<PropertyKey, BehaviourReferenceTarget>();
                            partitionChanges(
                                    previous,
                                    current,
                                    referenceChanges,
                                    inheritedReferences,
                                    localReferences);
                            var inheritedVectors =
                                    new LinkedHashMap<PropertyKey, EditorScene.Vector2>();
                            var localVectors =
                                    new LinkedHashMap<PropertyKey, EditorScene.Vector2>();
                            partitionChanges(
                                    previous,
                                    current,
                                    vectorChanges,
                                    inheritedVectors,
                                    localVectors);
                            if (resets.stream()
                                    .anyMatch(key ->
                                            !current.declaredBehaviours().contains(key.behaviour())
                                                    || previous.instanceOwns(key.behaviour())))
                                throw new IllegalStateException(
                                        "Expected an inherited field for reset");
                            PrefabFieldOverrides.edit(
                                    node,
                                    link.sourceId(),
                                    previous,
                                    current,
                                    inheritedChanges,
                                    inheritedReferences,
                                    inheritedVectors,
                                    resets);
                            if (!localChanges.isEmpty()
                                    || !localReferences.isEmpty()
                                    || !localVectors.isEmpty()) {
                                schemas.edit(
                                        additions(roots, link),
                                        previous,
                                        current.instanceBehaviours(),
                                        localChanges,
                                        localReferences);
                                schemas.editVectors(
                                        additions(roots, link),
                                        previous,
                                        current.instanceBehaviours(),
                                        localVectors);
                            }
                            if (!link.root()) {
                                if (!name.equals(current.name()))
                                    throw new IllegalArgumentException(
                                            "Edit inherited name in the prefab source");
                                if (!transform.equals(current.transform()))
                                    node.withObjectProperty("positionOverrides")
                                            .putObject(link.sourceId())
                                            .put("x", transform.x())
                                            .put("y", transform.y());
                                return;
                            }
                        }
                        node.put("name", name.strip());
                        if (!previous.transform().equals(transform)) {
                            var data = node.withObjectProperty("transform");
                            data.remove("x");
                            data.remove("y");
                            data.putObject("position")
                                    .put("x", transform.x())
                                    .put("y", transform.y());
                        }
                    });
        }
    }

    private static <T> void partitionChanges(
            GameObject previous,
            GameObject current,
            Map<PropertyKey, T> changes,
            Map<PropertyKey, T> inherited,
            Map<PropertyKey, T> local) {
        changes.forEach((key, value) -> {
            boolean owned = current.instanceOwns(key.behaviour());
            if (owned != previous.instanceOwns(key.behaviour()))
                throw new IllegalStateException("Behaviour ownership has changed: " + key);
            (owned ? local : inherited).put(key, value);
        });
    }

    private static EditorScene.GameObject findObject(
            List<EditorScene.GameObject> objects, String id) {
        for (var object : objects) {
            if (object.id().equals(id)) return object;
            var child = findObject(object.children(), id);
            if (child != null) return child;
        }
        return null;
    }

    private static boolean matchesAncestors(
            List<GameObject> objects,
            String id,
            List<GameObjectDocument.PositionAncestor> expected,
            List<GameObjectDocument.PositionAncestor> path) {
        for (var object : objects) {
            if (object.id().equals(id)) return path.equals(expected);
            var children = new ArrayList<>(path);
            children.add(new GameObjectDocument.PositionAncestor(object));
            if (matchesAncestors(object.children(), id, expected, children)) return true;
        }
        return false;
    }

    private interface Mutation {
        void apply(ArrayNode roots, BehaviourSchemas schemas, List<EditorScene.GameObject> before);
    }

    private static synchronized List<EditorScene.GameObject> mutate(
            SceneFile arena, Mutation change) {
        var path = arena.path();
        SceneFile.EditDocument edit;
        try {
            edit = arena.forEdit();
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        var document = edit.value();
        var original = document.deepCopy();
        var roots = (ArrayNode) document.get("gameObjects");
        var schemas = arena.schemas();
        var library = path.getParent().endsWith("prefabs") ? null : arena.library();
        var before = objects(roots, new HashSet<>(), schemas, library);
        change.apply(roots, schemas, before);
        var result = objects(roots, new HashSet<>(), schemas, library);
        if (document.equals(original)) return result;
        try {
            arena.publishEdit(edit);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        return result;
    }

    private record Location(ArrayNode siblings, int index, ObjectNode node) {}

    static ObjectNode readDocument(Path path) {
        if (Files.isSymbolicLink(path.getParent()) || Files.isSymbolicLink(path))
            throw new IllegalArgumentException("Invalid authoring path " + path);
        try (var input = Files.newInputStream(path)) {
            if (JSON.readTree(input) instanceof ObjectNode root
                    && root.path("gameObjects").isArray()) return root;
            throw new GameObjectDocument.InvalidDocument("Expected a gameObjects array in " + path);
        } catch (JsonProcessingException failure) {
            throw new GameObjectDocument.InvalidDocument(
                    "Invalid authoring document " + path, failure);
        } catch (IOException failure) {
            throw new UncheckedIOException("Reading " + path, failure);
        }
    }

    private static ArrayNode localChildren(ObjectNode node) {
        if (node.has("prefab"))
            throw new IllegalArgumentException("Cannot add children inside a prefab instance");
        return node.withArray("children");
    }

    private static Location locate(ArrayNode roots, String id) {
        var location = find(roots, id);
        if (location == null) throw new IllegalArgumentException("Unavailable GameObject: " + id);
        return location;
    }

    private static Location find(ArrayNode siblings, String id) {
        for (int i = 0; i < siblings.size(); i++) {
            var node = (ObjectNode) siblings.get(i);
            if (node.get("id").textValue().equals(id)) return new Location(siblings, i, node);
            if (node.get("children") instanceof ArrayNode children) {
                var location = find(children, id);
                if (location != null) return location;
            }
        }
        return null;
    }

    static Transform transform(JsonNode node) {
        var data = node.get("transform");
        if (data == null) return Transform.IDENTITY;
        if (!data.isObject())
            throw new IllegalArgumentException("Expected a local Transform object");
        var position = data.has("position") ? data.get("position") : data;
        if (!position.isObject())
            throw new IllegalArgumentException("Expected Transform position vector");
        return new Transform(pixel(position, "x"), pixel(position, "y"));
    }

    // Older Studio descriptors allowed subpixel positions. Reading never rewrites the file.
    private static int pixel(JsonNode data, String axis) {
        double rounded = Math.rint(number(data, axis, 0));
        if (!Double.isFinite(rounded) || rounded < Integer.MIN_VALUE || rounded > Integer.MAX_VALUE)
            throw new IllegalArgumentException(
                    "Transform " + axis + " is outside the signed pixel range");
        return (int) rounded;
    }

    private static double number(JsonNode data, String field, double fallback) {
        var value = data.get(field);
        if (value == null) return fallback;
        if (!value.isNumber())
            throw new IllegalArgumentException("Invalid Transform value: " + field);
        return value.doubleValue();
    }

    static List<EditorScene.GameObject> objects(
            JsonNode entries, Set<String> ids, BehaviourSchemas schemas, ProjectPrefabs library) {
        var result = new ArrayList<EditorScene.GameObject>(entries.size());
        for (var entry : entries) {
            if (entry.has("prefab")) {
                if (library == null)
                    throw new IllegalArgumentException("Nested prefab instances are unsupported");
                result.add(library.instantiate(entry, ids, schemas));
                continue;
            }
            String id = entry.path("id").textValue();
            var children = entry.get("children");
            if (children != null && !children.isArray())
                throw new IllegalArgumentException("Expected children array on " + id);
            if (!ids.add(id)) throw new IllegalArgumentException("Duplicate GameObject id: " + id);
            var types = behaviours(entry);
            schemas.resetIssues(entry);
            result.add(
                    new EditorScene.GameObject(
                            id,
                            entry.path("name").textValue(),
                            transform(entry),
                            types,
                            children == null ? List.of() : objects(children, ids, schemas, library),
                            schemas.properties(types, entry),
                            null,
                            types,
                            List.of(),
                            schemas.references(types, entry),
                            schemas.vectors(types, entry),
                            schemas.issues(entry, types)));
        }
        return List.copyOf(result);
    }

    static List<String> behaviours(JsonNode entry) {
        var types = entry.get("behaviours");
        if (types == null) return List.of();
        if (!types.isArray()) throw new IllegalArgumentException("Expected behaviours array");
        var names = new ArrayList<String>(types.size());
        for (var type : types) {
            if (!type.isTextual() || type.textValue().isBlank() || names.contains(type.textValue()))
                throw new IllegalArgumentException(
                        "Expected distinct nonblank behaviour type names");
            names.add(type.textValue());
        }
        return names;
    }
}
