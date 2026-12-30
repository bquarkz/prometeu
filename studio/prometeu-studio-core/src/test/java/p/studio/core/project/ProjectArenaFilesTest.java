package p.studio.core.project;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ArenaBehaviourProvider;
import p.studio.api.project.DocumentHistory;
import p.studio.api.project.EditorScene;
import p.studio.api.project.EditorScene.BehaviourReferenceField;
import p.studio.api.project.EditorScene.BehaviourUI;
import p.studio.api.project.EditorScene.GameObject;
import p.studio.api.project.EditorScene.GameObjectUI;
import p.studio.api.project.EditorScene.GlyphUI;
import p.studio.api.project.EditorScene.IntegerField;
import p.studio.api.project.EditorScene.IntegerProperty;
import p.studio.api.project.EditorScene.Placement;
import p.studio.api.project.EditorScene.PropertyKey;
import p.studio.api.project.EditorScene.Transform;
import p.studio.api.project.EditorScene.UIRect;
import p.studio.api.project.GameObjectDocument.InterruptedChange;
import p.studio.api.project.GameObjectDocument.InvalidDocument;
import p.studio.api.project.GameObjectDocument.PositionAncestor;
import p.studio.api.project.GameObjectDocument.PositionChange;
import p.studio.api.project.ScenePlayComposition.Row;
import p.studio.api.project.SceneTilemap;
import p.studio.api.project.SceneTilemapEdits;

class ProjectArenaFilesTest {
    @TempDir Path project;

    @Test
    void sceneTilemapsPersistAndShareDocumentHistory() throws Exception {
        var scene = ProjectSceneFiles.create(project, "Maps");
        var history = new DocumentHistory(scene);
        var cell = new SceneTilemap.Cell(-2, 4, "wall", "original:workshop", true, false);
        var map =
                new SceneTilemap(
                        UUID.randomUUID(),
                        "Terrain",
                        UUID.randomUUID(),
                        32,
                        3,
                        2,
                        -1,
                        1,
                        0.5f,
                        List.of(cell));
        history.execute(() -> scene.replaceTilemaps(List.of(), List.of(map)));
        assertEquals(List.of(map), scene.authoredTilemaps());
        assertFalse(scene.deleteIfEmpty());
        assertEquals(new SceneTilemap.Bounds(-2, 4, -2, 4), map.bounds().orElseThrow());
        assertEquals(List.of(map), ProjectSceneFiles.list(project).getFirst().authoredTilemaps());
        assertThrows(
                IllegalStateException.class, () -> scene.replaceTilemaps(List.of(), List.of()));
        history.undo();
        assertEquals(List.of(), scene.authoredTilemaps());
        history.redo();
        assertEquals(List.of(map), scene.authoredTilemaps());
        history.execute(() -> scene.replaceTilemaps(List.of(map), List.of()));
        assertTrue(scene.authoredTilemaps().isEmpty());
        history.undo();
        assertEquals(List.of(map), scene.authoredTilemaps());
    }

    @Test
    void interruptedUndoAndRedoCanBeConfirmedWithoutRepeatingRestore() {
        var source = ProjectSceneFiles.create(project, "History recovery");
        var failAfterRestore = new AtomicBoolean();
        var scene =
                (EditorScene)
                        Proxy.newProxyInstance(
                                EditorScene.class.getClassLoader(),
                                new Class<?>[] {EditorScene.class},
                                (proxy, method, args) -> {
                                    try {
                                        var result = method.invoke(source, args);
                                        if (method.getName().equals("restoreChange")
                                                && failAfterRestore.getAndSet(false))
                                            throw new IllegalStateException(
                                                    "injected after restore");
                                        return result;
                                    } catch (InvocationTargetException failure) {
                                        throw failure.getCause();
                                    }
                                });
        var history = new DocumentHistory(scene);
        var map =
                new SceneTilemap(
                        UUID.randomUUID(), "Map", UUID.randomUUID(), 8, 0, 0, 0, 1, 1, List.of());
        history.execute(() -> scene.replaceTilemaps(List.of(), List.of(map)));
        failAfterRestore.set(true);
        assertThrows(IllegalStateException.class, history::undo);
        assertTrue(history.matchesPending(false, true));
        assertTrue(history.confirmPending(false));
        assertFalse(history.canUndo());
        assertTrue(history.canRedo());
        assertTrue(scene.authoredTilemaps().isEmpty());
        failAfterRestore.set(true);
        assertThrows(IllegalStateException.class, history::redo);
        assertTrue(history.matchesPending(true, true));
        assertTrue(history.confirmPending(true));
        assertEquals(List.of(map), scene.authoredTilemaps());
        history.undo();
        assertTrue(scene.authoredTilemaps().isEmpty());
    }

    @Test
    void interruptedMovementIsConfirmedOnlyForExactCurrentTransition() {
        var scene = ProjectSceneFiles.create(project, "Movement");
        scene.add(null, "object", "Object");
        var history = new DocumentHistory(scene);
        var changes =
                List.of(new PositionChange(scene.load().getFirst(), new Transform(7, 9), false));
        var interrupted =
                assertThrows(
                        InterruptedChange.class,
                        () ->
                                history.execute(() -> {
                                    scene.movePositions(changes);
                                    throw new IllegalStateException("after movement");
                                }));
        assertTrue(scene.isPositionTransition(interrupted.change(), changes));
        assertTrue(history.confirmApplied(interrupted.change()));
        history.undo();
        assertEquals(Transform.IDENTITY, scene.load().getFirst().transform());

        var other = ProjectSceneFiles.create(project, "Changed");
        other.add(null, "object", "Object");
        var otherHistory = new DocumentHistory(other);
        var otherChanges =
                List.of(new PositionChange(other.load().getFirst(), new Transform(7, 9), false));
        var stale =
                assertThrows(
                        InterruptedChange.class,
                        () ->
                                otherHistory.execute(() -> {
                                    other.movePositions(otherChanges);
                                    throw new IllegalStateException("after movement");
                                }));
        assertTrue(other.isPositionTransition(stale.change(), otherChanges));
        other.add(null, "later", "Later edit");
        assertFalse(otherHistory.confirmApplied(stale.change()));
        assertFalse(otherHistory.canUndo());
    }

    @Test
    void interruptedTilemapHistoryRejectsChangedOrUnrelatedRevisions() {
        var scene = ProjectSceneFiles.create(project, "Maps");
        var history = new DocumentHistory(scene);
        var map =
                new SceneTilemap(
                        UUID.randomUUID(), "Map", UUID.randomUUID(), 8, 0, 0, 0, 1, 1, List.of());
        var interrupted =
                assertThrows(
                        InterruptedChange.class,
                        () ->
                                history.execute(() -> {
                                    scene.replaceTilemaps(List.of(), List.of(map));
                                    throw new IllegalStateException("after edit");
                                }));
        assertTrue(scene.isTilemapTransition(interrupted.change(), List.of(), List.of(map)));
        scene.add(null, "later", "Later edit");
        assertFalse(history.confirmApplied(interrupted.change()));
        assertFalse(history.canUndo());

        var second = ProjectSceneFiles.create(project, "Other");
        var secondHistory = new DocumentHistory(second);
        var unrelated =
                assertThrows(
                        InterruptedChange.class,
                        () ->
                                secondHistory.execute(() -> {
                                    second.replaceTilemaps(List.of(), List.of(map));
                                    second.add(null, "extra", "Extra edit");
                                    throw new IllegalStateException("after unrelated edit");
                                }));
        assertFalse(second.isTilemapTransition(unrelated.change(), List.of(), List.of(map)));
    }

    @Test
    void tilemapsRejectDuplicateLayersAndPositions() {
        var id = UUID.randomUUID();
        var cell = new SceneTilemap.Cell(0, 0, "wall", "palette", false, false);
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new SceneTilemap(
                                id,
                                "Map",
                                UUID.randomUUID(),
                                16,
                                0,
                                0,
                                0,
                                1,
                                1,
                                List.of(cell, cell)));
        var scene = ProjectSceneFiles.create(project, "Maps");
        var first = new SceneTilemap(id, "First", UUID.randomUUID(), 16, 0, 0, 0, 1, 1, List.of());
        var second =
                new SceneTilemap(
                        UUID.randomUUID(),
                        "Second",
                        UUID.randomUUID(),
                        16,
                        0,
                        0,
                        0,
                        1,
                        1,
                        List.of());
        assertThrows(
                IllegalArgumentException.class,
                () -> scene.replaceTilemaps(List.of(), List.of(first, second)));
        assertTrue(scene.authoredTilemaps().isEmpty());
    }

    @Test
    void tilemapFillUsesFourNeighboursAndFullTileIdentity() {
        var first = new SceneTilemap.Cell(0, 0, "wall", "p", false, false);
        var same = new SceneTilemap.Cell(1, 0, "wall", "p", false, false);
        var different = new SceneTilemap.Cell(2, 0, "wall", "p", true, false);
        var diagonal = new SceneTilemap.Cell(2, 1, "wall", "p", false, false);
        var map =
                new SceneTilemap(
                        UUID.randomUUID(),
                        "Map",
                        UUID.randomUUID(),
                        16,
                        0,
                        0,
                        0,
                        1,
                        1,
                        List.of(first, same, different, diagonal));
        var region = SceneTilemapEdits.fillRegion(map, new SceneTilemapEdits.Position(0, 0), 10);
        assertEquals(
                Set.of(new SceneTilemapEdits.Position(0, 0), new SceneTilemapEdits.Position(1, 0)),
                region);
        assertTrue(
                SceneTilemapEdits.fillRegion(map, new SceneTilemapEdits.Position(-1, 0), 10)
                        .isEmpty());
        assertThrows(
                IllegalArgumentException.class,
                () -> SceneTilemapEdits.fillRegion(map, new SceneTilemapEdits.Position(0, 0), 1));
        assertEquals(
                List.of(
                        new SceneTilemapEdits.Position(-2, 0),
                        new SceneTilemapEdits.Position(-1, 0),
                        new SceneTilemapEdits.Position(0, 0)),
                SceneTilemapEdits.line(
                        new SceneTilemapEdits.Position(-2, 0),
                        new SceneTilemapEdits.Position(0, 0),
                        3));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        SceneTilemapEdits.line(
                                new SceneTilemapEdits.Position(Integer.MIN_VALUE, 0),
                                new SceneTilemapEdits.Position(Integer.MAX_VALUE, 0),
                                1024));
    }

    @Test
    void tilemapPackingNormalizesNegativeCellsAndChecksLimits() {
        var first = new SceneTilemap.Cell(-2, -1, "wall", "p", true, false);
        var last = new SceneTilemap.Cell(1, 0, "floor", "p", false, true);
        var map =
                new SceneTilemap(
                        UUID.randomUUID(),
                        "Map",
                        UUID.randomUUID(),
                        32,
                        4,
                        2,
                        3,
                        1,
                        2.5f,
                        List.of(first, last));
        var result = SceneTilemapPacking.prepare(map, 8).orElseThrow();
        assertEquals(4, result.layer());
        assertEquals(0, result.x());
        assertEquals(64, result.y());
        var layer = result.request().layers().getFirst();
        assertEquals(4, layer.width());
        assertEquals(2, layer.height());
        assertEquals(map.glyphBank().toString(), layer.glyphBankUuid());
        assertEquals("wall", layer.tiles().getFirst().artifactId());
        assertFalse(layer.tiles().get(1).active());
        assertEquals("floor", layer.tiles().getLast().artifactId());
        assertEquals(2.5f, layer.parallaxFactorY());
        var edited =
                SceneTilemapEdits.apply(
                        map,
                        Set.of(new SceneTilemapEdits.Position(-2, -1)),
                        "floor",
                        "new-palette",
                        false,
                        true);
        assertEquals("wall", map.cells().getFirst().tile());
        assertEquals("floor", edited.cells().getFirst().tile());
        assertEquals("new-palette", edited.cells().getFirst().palette());
        var erased =
                SceneTilemapEdits.apply(
                        edited,
                        Set.of(new SceneTilemapEdits.Position(-2, -1)),
                        null,
                        null,
                        false,
                        false);
        assertEquals(new SceneTilemap.Bounds(1, 0, 1, 0), erased.bounds().orElseThrow());
        assertThrows(IllegalArgumentException.class, () -> SceneTilemapPacking.prepare(map, 7));
        var empty =
                new SceneTilemap(
                        UUID.randomUUID(),
                        "Empty",
                        UUID.randomUUID(),
                        16,
                        0,
                        0,
                        0,
                        1,
                        1,
                        List.of());
        assertTrue(SceneTilemapPacking.prepare(empty, 0).isEmpty());
        var far =
                new SceneTilemap(
                        UUID.randomUUID(),
                        "Far",
                        UUID.randomUUID(),
                        128,
                        0,
                        Integer.MAX_VALUE,
                        0,
                        1,
                        1,
                        List.of(first));
        assertThrows(IllegalArgumentException.class, () -> SceneTilemapPacking.prepare(far, 1));
    }

    @Test
    void largeSparseMapsAreStagedOneAtATimeWithoutSharingTheirBudget() throws Exception {
        var registry = project.resolve("assets/.prometeu/index.json");
        Files.createDirectories(registry.getParent());
        Files.writeString(registry, "{\"assets\":[]}");
        var scene = ProjectSceneFiles.create(project, "Large maps");
        var maps = new ArrayList<SceneTilemap>();
        for (int layer = 0; layer < 4; layer++) {
            maps.add(
                    new SceneTilemap(
                            UUID.randomUUID(),
                            "Map " + layer,
                            UUID.randomUUID(),
                            16,
                            layer,
                            0,
                            0,
                            1,
                            1,
                            List.of(
                                    new SceneTilemap.Cell(0, 0, "first", "p", false, false),
                                    new SceneTilemap.Cell(511, 511, "last", "p", false, false))));
        }
        scene.replaceTilemaps(List.of(), maps);
        var emitted = new AtomicInteger();
        SceneTilemapCatalog.writeSnapshotFiles(
                project,
                512L * 512,
                (path, content) -> {
                    if (path.endsWith("scene-bank.pack-request.json")) {
                        try {
                            var root = new ObjectMapper().readTree(content);
                            var layer = root.path("layers").get(0);
                            assertEquals(512 * 512, layer.path("tiles").size());
                            assertEquals(
                                    "last",
                                    layer.path("tiles")
                                            .get(512 * 512 - 1)
                                            .path("artifact_id")
                                            .asText());
                            emitted.incrementAndGet();
                        } catch (IOException error) {
                            throw new UncheckedIOException(error);
                        }
                    }
                });
        assertEquals(4, emitted.get());
    }

    @Test
    void derivedTilemapCatalogIsDeterministicAndDoesNotMutateRegistry() throws Exception {
        var registry = project.resolve("assets/.prometeu/index.json");
        Files.createDirectories(registry.getParent());
        var registryContent =
                "{\"assets\":[{\"asset_id\":4,\"asset_uuid\":\"" + UUID.randomUUID() + "\"}]}";
        Files.writeString(registry, registryContent);
        var scene = ProjectSceneFiles.create(project, "Maps");
        var bank = UUID.randomUUID();
        var cell = new SceneTilemap.Cell(0, 0, "wall", "palette", false, false);
        var one =
                new SceneTilemap(
                        UUID.fromString("00000000-0000-0000-0000-000000000001"),
                        "One",
                        bank,
                        16,
                        0,
                        0,
                        0,
                        1,
                        1,
                        List.of(cell));
        var two =
                new SceneTilemap(
                        UUID.fromString("00000000-0000-0000-0000-000000000002"),
                        "Two",
                        bank,
                        16,
                        1,
                        0,
                        0,
                        1,
                        1,
                        List.of(cell));
        scene.replaceTilemaps(List.of(), List.of(two, one));
        var catalog = SceneTilemapCatalog.read(project);
        assertEquals(
                List.of(one.id(), two.id()),
                catalog.stream().map(asset -> asset.map().id()).toList());
        assertEquals(
                List.of(5, 6), catalog.stream().map(SceneTilemapCatalog.Asset::assetId).toList());
        assertEquals(catalog, SceneTilemapCatalog.read(project));
        assertEquals(registryContent, Files.readString(registry));
        assertThrows(
                IllegalArgumentException.class,
                () -> SceneTilemapCatalog.snapshotFiles(project, 0));
        var files = SceneTilemapCatalog.snapshotFiles(project, 1);
        var mapper = new ObjectMapper();
        var virtualIndex = mapper.readTree(files.get(Path.of("assets/.prometeu/index.json")));
        assertEquals(3, virtualIndex.path("assets").size());
        var requestPath =
                Path.of("assets")
                        .resolve(catalog.getFirst().root())
                        .resolve("scene-bank.pack-request.json");
        var request = mapper.readTree(files.get(requestPath));
        assertEquals(
                bank.toString(), request.path("layers").get(0).path("glyph_bank_uuid").asText());
        assertEquals(
                "wall",
                request.path("layers").get(0).path("tiles").get(0).path("artifact_id").asText());
        assertEquals(registryContent, Files.readString(registry));

        // A pack using the captured catalog must not pick up a later Scene edit.
        var capturedScenes = Map.of(scene.name(), List.copyOf(scene.authoredTilemaps()));
        scene.replaceTilemaps(List.of(two, one), List.of());
        assertEquals(catalog, SceneTilemapCatalog.read(project, capturedScenes));
        var capturedFiles = new HashMap<Path, byte[]>();
        SceneTilemapCatalog.writeSnapshotFiles(project, 1, catalog, capturedFiles::put);
        var capturedRequest = mapper.readTree(capturedFiles.get(requestPath));
        assertEquals(
                "wall",
                capturedRequest
                        .path("layers")
                        .get(0)
                        .path("tiles")
                        .get(0)
                        .path("artifact_id")
                        .asText());
        assertTrue(SceneTilemapCatalog.read(project).isEmpty());
    }

    @Test
    void deletingPrefabSubtreeCleansInstanceMetadataAndUndoRestoresIt() throws Exception {
        var first = ProjectSceneFiles.create(project, "First");
        first.add(null, "root", "Root");
        first.add("root", "child", "Child");
        first.add("child", "grand", "Grandchild");
        first.add("root", "sibling", "Sibling");
        var asset = first.createPrefab("root", "Rig").getFirst().prefab().asset();
        var second = ProjectSceneFiles.create(project, "Second");
        second.instantiatePrefab(null, "instance", asset);
        var paths =
                List.of(
                        project.resolve("scenes/First.json"),
                        project.resolve("scenes/Second.json"));
        var mapper = new ObjectMapper();
        for (var path : paths) {
            var json = (ObjectNode) mapper.readTree(path.toFile());
            var instance = (ObjectNode) json.withArray("gameObjects").get(0);
            for (var id : List.of("child", "grand", "sibling")) {
                instance.withObjectProperty("positionOverrides")
                        .putObject(id)
                        .put("x", 12)
                        .put("y", 4);
                instance.withObjectProperty("fieldOverrides")
                        .putObject(id)
                        .putObject("Unknown")
                        .put("value", 1);
                instance.withObjectProperty("removedBehaviours").putArray(id);
                instance.withObjectProperty("addedBehaviours").putObject(id).putArray("behaviours");
                instance.withObjectProperty("prefabIds")
                        .put(id, instance.path("id").asText() + "-" + id);
            }
            Files.writeString(path, mapper.writeValueAsString(json));
        }
        var before =
                paths.stream()
                        .map(path -> {
                            try {
                                return Files.readString(path);
                            } catch (IOException e) {
                                throw new UncheckedIOException(e);
                            }
                        })
                        .toList();
        assertEquals(2, first.load().getFirst().children().size());
        assertEquals(2, second.load().getFirst().children().size());
        var document = new ProjectPrefabFiles(project).open(asset);
        var history = new DocumentHistory(document);
        history.execute(() -> document.remove("child"));
        for (var path : paths) {
            var instance = mapper.readTree(path.toFile()).at("/gameObjects/0");
            for (var key :
                    List.of(
                            "positionOverrides",
                            "fieldOverrides",
                            "removedBehaviours",
                            "addedBehaviours",
                            "prefabIds")) {
                assertFalse(instance.path(key).has("child"));
                assertFalse(instance.path(key).has("grand"));
                assertTrue(instance.path(key).has("sibling"));
            }
        }
        assertEquals(
                "sibling",
                first.load().getFirst().children().getFirst().name().toLowerCase(Locale.ROOT));
        assertEquals(1, second.load().getFirst().children().size());
        history.undo();
        for (int i = 0; i < paths.size(); i++)
            assertEquals(before.get(i), Files.readString(paths.get(i)));
        assertEquals("child", document.load().getFirst().children().getFirst().id());
        history.redo();
        assertEquals("sibling", document.load().getFirst().children().getFirst().id());
        var changed = Files.readString(paths.getFirst()) + " ";
        Files.writeString(paths.getFirst(), changed);
        assertThrows(IllegalStateException.class, history::undo);
        assertEquals(changed, Files.readString(paths.getFirst()));
        assertEquals("sibling", document.load().getFirst().children().getFirst().id());
        assertTrue(history.canUndo());
    }

    @Test
    void deletingPrefabChildLeavesAllFilesUntouchedIfASceneCannotBeRead() throws Exception {
        var scene = ProjectSceneFiles.create(project, "Good");
        scene.add(null, "root", "Root");
        scene.add("root", "child", "Child");
        var asset = scene.createPrefab("root", "Rig").getFirst().prefab().asset();
        var source = new ProjectPrefabFiles(project).open(asset);
        var sourcePath = project.resolve("prefabs").resolve(asset.id() + ".json");
        var goodPath = project.resolve("scenes/Good.json");
        var badPath = project.resolve("scenes/Bad.json");
        Files.writeString(badPath, "{invalid");
        var beforeSource = Files.readString(sourcePath);
        var beforeGood = Files.readString(goodPath);
        var history = new DocumentHistory(source);
        assertThrows(
                UncheckedIOException.class, () -> history.execute(() -> source.remove("child")));
        assertEquals(beforeSource, Files.readString(sourcePath));
        assertEquals(beforeGood, Files.readString(goodPath));
        assertEquals("{invalid", Files.readString(badPath));
        assertFalse(history.canUndo());
    }

    @Test
    void invalidPrefabRemainsReachableWithoutHidingOtherSources() throws Exception {
        var library = new ProjectPrefabFiles(project);
        var good = library.create("Good");
        var invalidId = UUID.randomUUID();
        var invalidPath = project.resolve("prefabs").resolve(invalidId + ".json");
        Files.writeString(invalidPath, "{invalid");
        var listed = library.list();
        assertTrue(listed.contains(good));
        var invalid =
                listed.stream()
                        .filter(item -> item.id().equals(invalidId))
                        .findFirst()
                        .orElseThrow();
        var firstInvalid = invalid;
        assertThrows(InvalidDocument.class, () -> library.open(firstInvalid));
        Files.writeString(invalidPath, "{\"name\":\"Broken\",\"gameObjects\":[]}");
        invalid =
                library.list().stream()
                        .filter(item -> item.id().equals(invalidId))
                        .findFirst()
                        .orElseThrow();
        var source = invalid;
        assertEquals("Broken", source.name());
        assertThrows(InvalidDocument.class, () -> library.open(source));
    }

    @Test
    void externalPositionConflictRejectsWholeMoveWithoutHistoryEntry() throws Exception {
        var scene = ProjectSceneFiles.create(project, "ExternalMove");
        scene.add(null, "a", "A");
        scene.add(null, "b", "B");
        var original = scene.load();
        var path = project.resolve("scenes/ExternalMove.json");
        var json = new ObjectMapper();
        var external = (ObjectNode) json.readTree(path.toFile());
        ((ObjectNode) external.withArray("gameObjects").get(1))
                .putObject("transform")
                .putObject("position")
                .put("x", 33)
                .put("y", 44);
        Files.writeString(path, json.writeValueAsString(external));
        var externalBytes = Files.readAllBytes(path);
        var history = new DocumentHistory(scene);
        assertThrows(
                IllegalStateException.class,
                () ->
                        history.execute(() ->
                                scene.movePositions(
                                        List.of(
                                                new PositionChange(
                                                        original.get(0),
                                                        new Transform(1, 2),
                                                        false),
                                                new PositionChange(
                                                        original.get(1),
                                                        new Transform(3, 4),
                                                        false)))));
        assertArrayEquals(externalBytes, Files.readAllBytes(path));
        assertFalse(history.canUndo());
        assertEquals(Transform.IDENTITY, scene.load().getFirst().transform());
    }

    @Test
    void unrelatedExternalDataIsPreservedByMove() throws Exception {
        var scene = ProjectSceneFiles.create(project, "ExternalData");
        scene.add(null, "a", "A");
        var original = scene.load().getFirst();
        var path = project.resolve("scenes/ExternalData.json");
        var json = new ObjectMapper();
        var external = (ObjectNode) json.readTree(path.toFile());
        external.putObject("futureData").put("external", "keep");
        Files.writeString(path, json.writeValueAsString(external));
        scene.movePositions(List.of(new PositionChange(original, new Transform(3, 4), false)));
        assertEquals("keep", json.readTree(path.toFile()).at("/futureData/external").asText());
        assertEquals(new Transform(3, 4), scene.load().getFirst().transform());
    }

    @Test
    void externalInspectorFieldConflictPreservesFileAndHistory() throws Exception {
        var schemas = Files.createDirectories(project.resolve("behaviours"));
        Files.writeString(
                schemas.resolve("Motor.json"),
                "{\"fields\":[{\"id\":\"power\",\"type\":\"int\",\"min\":0,\"default\":3}]}");
        var path = Files.createDirectories(project.resolve("scenes")).resolve("Inspector.json");
        Files.writeString(
                path,
                "{\"gameObjects\":[{\"id\":\"a\",\"name\":\"A\",\"behaviours\":[\"Motor\"],\"behaviourProperties\":{\"Motor\":{\"power\":5}}}]}");
        var scene = ProjectSceneFiles.list(project).getFirst();
        var original = scene.load().getFirst();
        var external = (ObjectNode) new ObjectMapper().readTree(path.toFile());
        ((ObjectNode) external.at("/gameObjects/0/behaviourProperties/Motor")).put("power", 7);
        Files.writeString(path, external.toString());
        var externalBytes = Files.readAllBytes(path);
        var history = new DocumentHistory(scene);
        assertThrows(
                IllegalStateException.class,
                () ->
                        history.execute(() ->
                                scene.edit(
                                        original,
                                        original.name(),
                                        original.transform(),
                                        Map.of(new PropertyKey("Motor", "power"), 9))));
        assertArrayEquals(externalBytes, Files.readAllBytes(path));
        assertFalse(history.canUndo());
    }

    @Test
    void externalSceneEditRejectsUndoAndKeepsHistoryAvailable() throws Exception {
        var scene = ProjectSceneFiles.create(project, "ExternalUndo");
        scene.add(null, "a", "A");
        var history = new DocumentHistory(scene);
        var original = scene.load().getFirst();
        history.execute(() -> scene.edit(original, "Renamed", original.transform()));
        var path = project.resolve("scenes/ExternalUndo.json");
        var json = new ObjectMapper();
        var external = (ObjectNode) json.readTree(path.toFile());
        external.put("external", true);
        Files.writeString(path, external.toString());
        var externalBytes = Files.readAllBytes(path);
        assertThrows(IllegalStateException.class, history::undo);
        assertArrayEquals(externalBytes, Files.readAllBytes(path));
        assertTrue(history.canUndo());
        assertFalse(history.canRedo());
    }

    @Test
    void movementRejectsChangedAncestryWithoutWriting() throws Exception {
        var scene = ProjectSceneFiles.create(project, "Ancestry");
        scene.add(null, "parent", "Parent");
        scene.add("parent", "child", "Child");
        var parent = scene.load().getFirst();
        var child = parent.children().getFirst();
        var change =
                new PositionChange(
                        child, new Transform(2, 3), false, List.of(new PositionAncestor(parent)));
        scene.edit(parent, parent.name(), new Transform(5, 6));
        var path = project.resolve("scenes/Ancestry.json");
        var afterExternalEdit = Files.readString(path);
        assertThrows(IllegalStateException.class, () -> scene.movePositions(List.of(change)));
        assertEquals(afterExternalEdit, Files.readString(path));
        assertEquals(Transform.IDENTITY, scene.load().getFirst().children().getFirst().transform());
    }

    @Test
    void historyCombinesInspectorAndMovementAndRejectsExternalChanges() throws Exception {
        var scene = ProjectSceneFiles.create(project, "History");
        scene.add(null, "root", "Root");
        var history = new DocumentHistory(scene);
        var original = scene.load().getFirst();
        var originalBytes = Files.readString(project.resolve("scenes/History.json"));
        history.execute(() -> scene.edit(original, "Renamed", original.transform()));
        var renamed = scene.load().getFirst();
        history.execute(() ->
                scene.movePositions(
                        List.of(new PositionChange(renamed, new Transform(7, 9), false))));
        assertEquals(new Transform(7, 9), scene.load().getFirst().transform());
        history.undo();
        assertEquals(Transform.IDENTITY, scene.load().getFirst().transform());
        assertEquals("Renamed", scene.load().getFirst().name());
        history.undo();
        assertEquals(originalBytes, Files.readString(project.resolve("scenes/History.json")));
        history.redo();
        assertEquals("Renamed", scene.load().getFirst().name());
        var path = project.resolve("scenes/History.json");
        var externallyEdited = Files.readString(path) + "\n";
        Files.writeString(path, externallyEdited);
        assertThrows(IllegalStateException.class, history::redo);
        assertEquals(externallyEdited, Files.readString(path));
        assertTrue(history.canRedo());
    }

    @Test
    void interruptedPrefabChildMovementRespectsSourceRevision() {
        var scene = ProjectSceneFiles.create(project, "Prefab recovery");
        scene.add(null, "root", "Root");
        scene.add("root", "child", "Child");
        var instance = scene.createPrefab("root", "Rig").getFirst();
        var source = instance.prefab().asset();
        var child = instance.children().getFirst();
        var history = new DocumentHistory(scene);
        var changes = List.of(new PositionChange(child, new Transform(4, 5), false));
        var interrupted =
                assertThrows(
                        InterruptedChange.class,
                        () ->
                                history.execute(() -> {
                                    scene.movePositions(changes);
                                    throw new IllegalStateException("after movement");
                                }));
        assertTrue(scene.isPositionTransition(interrupted.change(), changes));
        assertTrue(history.confirmApplied(interrupted.change()));
        history.undo();
        assertFalse(
                scene.load().getFirst().children().getFirst().positionInheritance().overridden());

        var current = scene.load().getFirst().children().getFirst();
        var next = List.of(new PositionChange(current, new Transform(6, 7), false));
        var stale =
                assertThrows(
                        InterruptedChange.class,
                        () ->
                                history.execute(() -> {
                                    scene.movePositions(next);
                                    throw new IllegalStateException("after movement");
                                }));
        var sourceChild = scene.loadPrefab(source).children().getFirst();
        scene.editPrefab(source, sourceChild, sourceChild.name(), new Transform(10, 11), Map.of());
        assertFalse(history.confirmApplied(stale.change()));
        assertEquals(
                new Transform(6, 7), scene.load().getFirst().children().getFirst().transform());
    }

    @Test
    void historyRestoresPrefabPositionInheritanceAndRejectsSourceChanges() {
        var scene = ProjectSceneFiles.create(project, "PrefabHistory");
        scene.add(null, "root", "Root");
        scene.add("root", "child", "Child");
        var instance = scene.createPrefab("root", "Rig").getFirst();
        var source = instance.prefab().asset();
        var history = new DocumentHistory(scene);
        var child = instance.children().getFirst();
        history.execute(() ->
                scene.movePositions(
                        List.of(new PositionChange(child, new Transform(4, 5), false))));
        assertTrue(
                scene.load().getFirst().children().getFirst().positionInheritance().overridden());
        history.undo();
        assertFalse(
                scene.load().getFirst().children().getFirst().positionInheritance().overridden());
        history.redo();
        assertEquals(
                new Transform(4, 5), scene.load().getFirst().children().getFirst().transform());
        var sourceChild = scene.loadPrefab(source).children().getFirst();
        scene.editPrefab(source, sourceChild, sourceChild.name(), new Transform(10, 11), Map.of());
        assertThrows(IllegalStateException.class, history::undo);
        assertEquals(
                new Transform(4, 5), scene.load().getFirst().children().getFirst().transform());
    }

    @Test
    void batchPositionsAreAtomicAndPrefabChildCanOverrideAndReset() throws Exception {
        var scene = ProjectSceneFiles.create(project, "Lab");
        scene.add(null, "root", "Root");
        scene.add("root", "child", "Child");
        var instance = scene.createPrefab("root", "Rig").getFirst();
        var child = instance.children().getFirst();
        var source = instance.prefab().asset();
        var moved =
                scene.movePositions(
                                List.of(
                                        new PositionChange(instance, new Transform(7, 8), false),
                                        new PositionChange(child, new Transform(2, 3), false)))
                        .getFirst();
        assertEquals(new Transform(7, 8), moved.transform());
        assertEquals(new Transform(2, 3), moved.children().getFirst().transform());
        assertTrue(moved.children().getFirst().positionInheritance().overridden());
        assertEquals(
                Transform.IDENTITY, scene.loadPrefab(source).children().getFirst().transform());
        var sourceChild = scene.loadPrefab(source).children().getFirst();
        scene.editPrefab(source, sourceChild, sourceChild.name(), new Transform(12, 13), Map.of());
        var afterSourceEdit = scene.load().getFirst();
        assertEquals(new Transform(2, 3), afterSourceEdit.children().getFirst().transform());
        var path = project.resolve("scenes/Lab.json");
        var before = Files.readString(path);
        assertThrows(
                IllegalStateException.class,
                () ->
                        scene.movePositions(
                                List.of(
                                        new PositionChange(
                                                afterSourceEdit, new Transform(9, 9), false),
                                        new PositionChange(child, new Transform(8, 8), false))));
        assertEquals(before, Files.readString(path));
        var reset =
                scene.movePositions(
                                List.of(
                                        new PositionChange(
                                                afterSourceEdit.children().getFirst(),
                                                Transform.IDENTITY,
                                                true)))
                        .getFirst()
                        .children()
                        .getFirst();
        assertEquals(new Transform(12, 13), reset.transform());
        assertFalse(reset.positionInheritance().overridden());
    }

    @Test
    void incompatibleSavedFieldsCanBeRepairedWithoutLosingOtherData() throws Exception {
        var schemas = Files.createDirectories(project.resolve("behaviours"));
        Files.writeString(
                schemas.resolve("Motor.json"),
                """
                {"fields":[{"id":"power","type":"int","min":0,"default":3}]}
                """);
        var path = Files.createDirectories(project.resolve("scenes")).resolve("Lab.json");
        var original =
                """
                {"gameObjects":[{"id":"a","name":"A","behaviours":["Motor"],
                "behaviourProperties":{"Motor":{"power":"old","future":7}}}]}
                """;
        Files.writeString(path, original);
        var scene = ProjectSceneFiles.list(project).getFirst();
        var object = scene.load().getFirst();
        assertEquals(original, Files.readString(path));
        assertEquals(1, object.issues().size());
        var issue = object.issues().getFirst();
        assertEquals("\"old\"", issue.savedJson());
        scene.edit(object, "Renamed", object.transform());
        object = scene.load().getFirst();
        assertEquals(
                "old",
                new ObjectMapper()
                        .readTree(path.toFile())
                        .at("/gameObjects/0/behaviourProperties/Motor/power")
                        .textValue());
        var stale = object;
        assertThrows(
                IllegalArgumentException.class, () -> scene.repairField(stale, issue, "-1", false));
        var repaired = scene.repairField(object, issue, "4", false).getFirst();
        assertTrue(repaired.issues().isEmpty());
        assertEquals(4, repaired.properties().get(new PropertyKey("Motor", "power")).value());
        assertEquals(
                7,
                new ObjectMapper()
                        .readTree(path.toFile())
                        .at("/gameObjects/0/behaviourProperties/Motor/future")
                        .intValue());
        assertThrows(
                IllegalStateException.class, () -> scene.repairField(stale, issue, "5", false));
    }

    @Test
    void incompatiblePrefabOverrideCanBeRepairedOrResetWithoutChangingTheSource() throws Exception {
        var schemas = Files.createDirectories(project.resolve("behaviours"));
        Files.writeString(
                schemas.resolve("Motor.json"),
                """
                {"fields":[{"id":"power","type":"int","min":0,"default":3}]}
                """);
        var path = Files.createDirectories(project.resolve("scenes")).resolve("Lab.json");
        Files.writeString(
                path,
                """
                {"gameObjects":[{"id":"a","name":"A","behaviours":["Motor"],
                "behaviourProperties":{"Motor":{"power":5}}}]}
                """);
        var scene = ProjectSceneFiles.list(project).getFirst();
        var prefab = scene.createPrefab("a", "A").getFirst().prefab().asset();
        var mapper = new ObjectMapper();
        var data = (ObjectNode) mapper.readTree(path.toFile());
        ((ObjectNode) data.at("/gameObjects/0"))
                .putObject("fieldOverrides")
                .putObject("a")
                .putObject("Motor")
                .put("power", "old");
        mapper.writeValue(path.toFile(), data);
        var instance = scene.load().getFirst();
        assertEquals(1, instance.issues().size());
        assertTrue(instance.issues().getFirst().override());
        var fixed = scene.repairField(instance, instance.issues().getFirst(), "", true).getFirst();
        assertTrue(fixed.issues().isEmpty());
        assertEquals(5, fixed.properties().get(new PropertyKey("Motor", "power")).value());
        assertEquals(
                5,
                scene.loadPrefab(prefab)
                        .properties()
                        .get(new PropertyKey("Motor", "power"))
                        .value());
    }

    @Test
    void incompatibleVectorsAndReferencesRemainEditable() throws Exception {
        Files.writeString(project.resolve("prometeu.json"), "{}");
        var vector = new EditorScene.Vector2Field(0, 20, new EditorScene.Vector2(0, 0));
        var reference = new BehaviourReferenceField("Peer", false, null);
        var schema =
                new ArenaBehaviourProvider.Schema(
                        "MotorDef",
                        Map.of(),
                        Map.of("peer", reference),
                        "",
                        null,
                        ArenaBehaviourProvider.Domain.ARENA,
                        Map.of("offset", vector));
        var provider =
                new ArenaBehaviourProvider() {
                    public String language() {
                        return "test";
                    }

                    public Map<String, Schema> discover(Path project, int stdlib, String target) {
                        return Map.of("Motor", schema);
                    }
                };
        var file = Files.createDirectories(project.resolve("scenes")).resolve("Lab.json");
        Files.writeString(
                file,
                """
                {"gameObjects":[{"id":"a","name":"A","behaviours":["Motor"],
                "behaviourProperties":{"Motor":{"offset":9,"peer":42}}},
                {"id":"b","name":"B","behaviours":["Peer"]}]}
                """);
        var scene = ProjectSceneFiles.list(project, provider).getFirst();
        var object = scene.load().getFirst();
        assertEquals(2, object.issues().size());
        var offset =
                object.issues().stream()
                        .filter(i -> i.key().field().equals("offset"))
                        .findFirst()
                        .orElseThrow();
        object = scene.repairField(object, offset, "{\"x\":2,\"y\":3}", false).getFirst();
        assertEquals(1, object.issues().size());
        object = scene.repairField(object, object.issues().getFirst(), "\"b\"", false).getFirst();
        assertTrue(object.issues().isEmpty());
        assertEquals(
                new EditorScene.Vector2(2, 3),
                object.vectors().get(new PropertyKey("Motor", "offset")).value());
        assertEquals(
                "b", object.references().get(new PropertyKey("Motor", "peer")).value().objectId());
    }

    @Test
    void temporarilyUnavailableSchemaKeepsTheSceneEditableAndItsDataIntact() throws Exception {
        Files.writeString(project.resolve("prometeu.json"), "{}");
        var provider =
                new ArenaBehaviourProvider() {
                    public String language() {
                        return "test";
                    }

                    public Map<String, Schema> discover(Path project, int stdlib, String target) {
                        throw new IllegalArgumentException("Source has an error");
                    }
                };
        var file = Files.createDirectories(project.resolve("scenes")).resolve("Lab.json");
        Files.writeString(
                file,
                """
                {"gameObjects":[{"id":"a","name":"A","behaviours":["Motor"],
                "behaviourProperties":{"Motor":{"value":7}}}]}
                """);
        var scene = ProjectSceneFiles.list(project, provider).getFirst();
        var object = scene.load().getFirst();
        assertEquals("Source has an error", object.issues().getFirst().message());
        scene.edit(object, "Renamed", object.transform());
        assertEquals(
                7,
                new ObjectMapper()
                        .readTree(file.toFile())
                        .at("/gameObjects/0/behaviourProperties/Motor/value")
                        .intValue());
    }

    @Test
    void uiHierarchySurvivesReopenAndCountsAsSceneContent() {
        var scene = ProjectSceneFiles.create(project, "Hud");
        assertTrue(scene.composition().ui().isEmpty());
        var point = EditorScene.UIPoint.CENTER;
        assertEquals(2, point.x(5));
        assertEquals(3, point.y(7));
        assertEquals(5, EditorScene.UIPoint.BOTTOM_RIGHT.x(5));
        var bank = UUID.fromString("00000000-0000-0000-0000-000000000001");
        var glyph = new GlyphUI(bank, "tile", "palette");
        var child =
                new GameObjectUI(
                        "child",
                        "Child",
                        -3,
                        4,
                        5,
                        7,
                        point,
                        point,
                        List.of(
                                new BehaviourUI(
                                        UUID.randomUUID().toString(),
                                        "GlyphUI",
                                        glyph,
                                        Map.of(),
                                        Map.of())),
                        List.of());
        var root =
                new GameObjectUI(
                        "root", "Root", 1, 2, 10, 20, point, point, List.of(), List.of(child));
        scene.setUI(List.of(root));
        assertFalse(scene.deleteIfEmpty());
        assertEquals(List.of(root), ProjectSceneFiles.list(project).getFirst().composition().ui());
        assertThrows(IllegalArgumentException.class, () -> scene.setUI(List.of(root, root)));
        assertEquals(List.of(root), scene.composition().ui());
    }

    @Test
    void uiAlignmentUsesIndependentPointsWithoutClippingToParent() {
        var topLeft = EditorScene.UIPoint.TOP_LEFT;
        var center = EditorScene.UIPoint.CENTER;
        var rect = new UIRect(0, 0, 640, 360);
        var component =
                new GameObjectUI("hud", "HUD", 4, 4, 0, 0, topLeft, center, List.of(), List.of());
        assertEquals(new UIRect(0, 0, 8, 8), component.glyphBounds(component.bounds(rect), 8, 8));
        var centered =
                new GameObjectUI(
                        "child", "Child", -3, 2, 5, 7, center, center, List.of(), List.of());
        assertEquals(new UIRect(1, 6, 5, 7), centered.bounds(new UIRect(4, 4, 5, 7)));
    }

    @Test
    void legacyGlyphAlignmentIsIgnoredWithoutRewritingAndRemovedOnSave() throws Exception {
        var scene = ProjectSceneFiles.create(project, "Legacy UI");
        var file = project.resolve("scenes/Legacy UI.json");
        String old =
                """
                {"gameObjects":[],"ui":[{"id":"parent","name":"Parent","x":0,"y":0,"width":8,"height":8,
                "anchor":"TOP_LEFT","pivot":"CENTER","children":[],"extensions":[{"kind":"glyph","glyph":{
                "bank":"00000000-0000-0000-0000-000000000001","tile":"heart","palette":"red","anchor":"BOTTOM_RIGHT","pivot":"TOP"}}]}]}
                """;
        Files.writeString(file, old);
        var ui = scene.composition().ui();
        assertEquals(
                ui.getFirst().behaviours().getFirst().id(),
                scene.composition().ui().getFirst().behaviours().getFirst().id());
        assertEquals(old, Files.readString(file));
        assertEquals(EditorScene.UIPoint.CENTER, ui.getFirst().pivot());
        scene.setUI(ui);
        var glyph = new ObjectMapper().readTree(file.toFile()).at("/ui/0/behaviours/0/glyph");
        assertFalse(glyph.has("anchor"));
        assertFalse(glyph.has("pivot"));
        Files.writeString(file, old);
        scene.setAutoEnter(false);
        glyph = new ObjectMapper().readTree(file.toFile()).at("/ui/0/behaviours/0/glyph");
        assertFalse(glyph.has("anchor"));
        assertFalse(glyph.has("pivot"));
        Files.writeString(
                file, old.replace("\"tile\":\"heart\"", "\"surprise\":true,\"tile\":\"heart\""));
        assertThrows(IllegalArgumentException.class, scene::composition);
    }

    @Test
    void legacyGlyphsKeepOrderAndDistinctStableAttachmentIds() throws Exception {
        var scene = ProjectSceneFiles.create(project, "Legacy attachments");
        var file = project.resolve("scenes/Legacy attachments.json");
        Files.writeString(
                file,
                """
                {"gameObjects":[],"ui":[{"id":"hud","name":"HUD","x":0,"y":0,"width":8,"height":8,
                "anchor":"TOP_LEFT","pivot":"CENTER","children":[],"extensions":[
                {"kind":"glyph","glyph":{"bank":"00000000-0000-0000-0000-000000000001","tile":"first","palette":"red"}},
                {"kind":"glyph","glyph":{"bank":"00000000-0000-0000-0000-000000000001","tile":"second","palette":"red"}}]}]}
                """);
        var ui = scene.composition().ui();
        var behaviours = ui.getFirst().behaviours();
        assertEquals(
                List.of("first", "second"),
                behaviours.stream().map(b -> b.glyph().tile()).toList());
        assertNotEquals(behaviours.get(0).id(), behaviours.get(1).id());
        assertEquals(behaviours, scene.composition().ui().getFirst().behaviours());
        scene.setUI(ui);
        assertEquals(
                behaviours,
                ProjectSceneFiles.list(project)
                        .getFirst()
                        .composition()
                        .ui()
                        .getFirst()
                        .behaviours());
        var persisted = new ObjectMapper().readTree(file.toFile()).at("/ui/0");
        assertFalse(persisted.has("extensions"));
        assertEquals(2, persisted.path("behaviours").size());
    }

    @Test
    void oldAndCanonicalGlyphNamesMigrateWithoutChangingIdsOrOpeningFile() throws Exception {
        var scene = ProjectSceneFiles.create(project, "Mixed glyphs");
        var file = project.resolve("scenes/Mixed glyphs.json");
        var original =
                """
                {"gameObjects":[],"ui":[{"id":"hud","name":"HUD","x":0,"y":0,"width":8,"height":8,
                "anchor":"TOP_LEFT","pivot":"CENTER","children":[],"behaviours":[
                {"id":"old","type":"UIGlyph","glyph":{"bank":"00000000-0000-0000-0000-000000000001","tile":"first","palette":"red"}},
                {"id":"new","type":"GlyphUI","glyph":{"bank":"00000000-0000-0000-0000-000000000001","tile":"second","palette":"red"}}]}]}
                """;
        Files.writeString(file, original);
        var ui = scene.composition().ui();
        assertEquals(original, Files.readString(file));
        assertEquals(
                List.of("old", "new"),
                ui.getFirst().behaviours().stream().map(b -> b.id()).toList());
        assertEquals(
                List.of("GlyphUI", "GlyphUI"),
                ui.getFirst().behaviours().stream().map(b -> b.type()).toList());
        scene.setUI(ui);
        var saved = new ObjectMapper().readTree(file.toFile()).at("/ui/0/behaviours");
        assertEquals("GlyphUI", saved.get(0).path("type").asText());
        assertEquals("GlyphUI", saved.get(1).path("type").asText());
        assertEquals(ui, ProjectSceneFiles.list(project).getFirst().composition().ui());
    }

    @Test
    void sceneAlwaysHasAStructuralArenaAndOnlyItsObjectsAreRoots() {
        var scene = ProjectSceneFiles.create(project, "Empty");
        assertNotNull(scene.composition().arena());
        assertTrue(scene.composition().arena().gameObjects().isEmpty());
        scene.add(null, "first", "First");
        scene.add("first", "child", "Child");
        scene.move("child", null, Placement.CHILD);
        var reopened = ProjectSceneFiles.list(project).getFirst().composition();
        assertEquals(
                List.of("first", "child"),
                reopened.arena().gameObjects().stream().map(GameObject::id).toList());
        assertTrue(reopened.arena().gameObjects().getFirst().children().isEmpty());
        assertThrows(
                UnsupportedOperationException.class, () -> reopened.arena().gameObjects().clear());
        assertTrue(Files.isRegularFile(project.resolve("scenes/Empty.json")));
        assertFalse(Files.exists(project.resolve("arenas")));
    }

    @Test
    void playPersistsCanonicalSceneSelectionOrderAndDiscoversWithoutConfiguration()
            throws Exception {
        var second = ProjectSceneFiles.create(project, "B");
        second.setAutoEnter(false);
        ProjectSceneFiles.create(project, "A");
        var discovered = ScenePlayCompositionFiles.forPlay(project, "pbs").orElseThrow();
        assertEquals(List.of("A", "B"), discovered.scenes().stream().map(Row::name).toList());
        assertTrue(discovered.scenes().stream().allMatch(Row::loaded));
        assertFalse(second.composition().autoEnter());
        var configured = discovered.move(0, 1).change("B", false);
        ScenePlayCompositionFiles.save(project, configured);
        var json = new ObjectMapper().readTree(project.resolve("scenes/.play.json").toFile());
        assertTrue(json.has("scenes"));
        assertEquals(1, json.size());
        var legacy = ((ObjectNode) json).put("backgroundRgb", 0x112233);
        Files.writeString(project.resolve("scenes/.play.json"), legacy.toString());
        assertEquals(configured, ScenePlayCompositionFiles.forPlay(project, "pbs").orElseThrow());
        assertEquals(
                List.of("A", "B"),
                ProjectSceneFiles.list(project).stream().map(EditorScene::name).toList());
        Files.writeString(project.resolve("scenes/.play.json"), "{\"arenas\":[]}");
        assertThrows(UncheckedIOException.class, () -> ScenePlayCompositionFiles.read(project));
    }

    @Test
    void injectedProviderSuppliesOneSharedCatalogForArenaAndPrefab() throws Exception {
        Files.writeString(
                project.resolve("prometeu.json"),
                """
                {"language":"another-language","stdlib":"7","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}
                """);
        Files.writeString(
                Files.createDirectories(project.resolve("scenes")).resolve("Lab.json"),
                """
                {"gameObjects":[{"id":"instance","name":"Rig","prefab":"00000000-0000-0000-0000-000000000001",
                  "prefabIds":{"source-peer":"instance-peer"}}]}
                """);
        Files.writeString(
                Files.createDirectories(project.resolve("prefabs"))
                        .resolve("00000000-0000-0000-0000-000000000001.json"),
                """
                {"name":"Rig","gameObjects":[{"id":"source-root","name":"Rig","behaviours":["Alternate","Local"],
                  "behaviourProperties":{"Alternate":{"power":17,"peer":"source-peer"},"Local":{"count":9}},
                  "children":[{"id":"source-peer","name":"Peer","behaviours":["Peer"]}]}]}
                """);
        Files.writeString(
                Files.createDirectories(project.resolve("behaviours")).resolve("Local.json"),
                """
                {"fields":[{"id":"count","type":"int","default":3}]}
                """);
        Files.writeString(project.resolve("alternate-translation.txt"), "Força");
        var discoveries = new AtomicInteger();
        var provider =
                new ArenaBehaviourProvider() {
                    @Override
                    public String language() {
                        return "injected";
                    }

                    @Override
                    public Map<String, Schema> discover(Path root, int stdlib, String target) {
                        discoveries.incrementAndGet();
                        assertEquals(project.toAbsolutePath(), root);
                        assertEquals(7, stdlib);
                        assertEquals("Game", target);
                        String translation;
                        try {
                            translation =
                                    Files.readString(root.resolve("alternate-translation.txt"));
                        } catch (IOException failure) {
                            throw new UncheckedIOException(failure);
                        }
                        return Map.of(
                                "Alternate",
                                new Schema(
                                        "AlternateDef",
                                        Map.of(
                                                "power",
                                                new IntegerField(Map.of("pt", translation), 0, 5)),
                                        Map.of(
                                                "peer",
                                                new BehaviourReferenceField("Peer", false, "")),
                                        "",
                                        "alternate:module"),
                                "Peer",
                                new Schema("PeerDef", Map.of()));
                    }
                };
        var arena = ProjectSceneFiles.list(project, provider).getFirst();
        var sameFile = ProjectSceneFiles.list(project, provider).getFirst();
        assertEquals(arena, sameFile);
        assertTrue(Set.of(arena).contains(sameFile));

        var composition = arena.composition();

        assertEquals(1, discoveries.get());
        assertEquals(Set.of("Alternate", "Peer"), composition.catalog().keySet());
        assertEquals(
                "Força",
                composition
                        .catalog()
                        .get("Alternate")
                        .fields()
                        .get("power")
                        .label(Locale.forLanguageTag("pt-BR"), "power"));
        assertEquals("alternate:module", composition.catalog().get("Alternate").module());
        var inherited = composition.arena().gameObjects().getFirst();
        assertEquals(17, inherited.properties().get(new PropertyKey("Alternate", "power")).value());
        assertEquals(9, inherited.properties().get(new PropertyKey("Local", "count")).value());
        assertEquals(
                "instance-peer",
                inherited
                        .references()
                        .get(new PropertyKey("Alternate", "peer"))
                        .value()
                        .objectId());
        var prefab = arena.loadPrefab(arena.prefabs().getFirst());
        assertEquals(
                "source-peer",
                prefab.references().get(new PropertyKey("Alternate", "peer")).value().objectId());
        assertEquals(2, discoveries.get());
    }

    @Test
    void prefabDeletionChecksReferencesAcrossSavedArenas() {
        var prefabs = new ProjectPrefabFiles(project);
        var asset = prefabs.create("Lamp");
        var board = ProjectSceneFiles.create(project, "Board");
        board.add(null, "stand", "Stand");
        board.instantiatePrefab("stand", "slot", asset);
        var menu = ProjectSceneFiles.create(project, "Menu");
        menu.instantiatePrefab(null, "indicator", asset);
        assertEquals(List.of("Board", "Menu"), prefabs.remove(asset));
        assertEquals(asset, prefabs.list().getFirst());
        board.remove("stand");
        menu.remove("indicator");
        assertTrue(prefabs.remove(asset).isEmpty());
        assertTrue(new ProjectPrefabFiles(project).list().isEmpty());
    }

    @Test
    void prefabRootPositionIsAuthoredButDoesNotDisplaceInstances() throws Exception {
        var scene = ProjectSceneFiles.create(project, "PrefabSource");
        scene.add(null, "root", "Root");
        scene.add("root", "child", "Child");
        var original = scene.createPrefab("root", "Rig").getFirst();
        var asset = original.prefab().asset();
        scene.movePositions(List.of(new PositionChange(original, new Transform(40, 50), false)));
        var other = scene.instantiatePrefab(null, "second", asset).getLast();
        scene.movePositions(List.of(new PositionChange(other, new Transform(90, 100), false)));
        var source = new ProjectPrefabFiles(project).open(asset);
        var path = project.resolve("scenes/PrefabSource.json");
        var sceneBytes = Files.readAllBytes(path);
        var history = new DocumentHistory(source);
        var root = source.load().getFirst();
        history.execute(() ->
                source.movePositions(
                        List.of(new PositionChange(root, new Transform(7, 8), false))));
        assertEquals(new Transform(7, 8), source.load().getFirst().transform());
        assertArrayEquals(sceneBytes, Files.readAllBytes(path));
        assertEquals(new Transform(40, 50), scene.load().getFirst().transform());
        assertEquals(new Transform(90, 100), scene.load().getLast().transform());
        history.undo();
        assertEquals(Transform.IDENTITY, source.load().getFirst().transform());
        history.redo();
        assertEquals(new Transform(7, 8), source.load().getFirst().transform());
        var current = source.load().getFirst();
        source.edit(current, current.name(), new Transform(11, 12), Map.of(), Set.of());
        assertEquals(new Transform(11, 12), source.load().getFirst().transform());
        assertArrayEquals(sceneBytes, Files.readAllBytes(path));
        assertEquals(new Transform(40, 50), scene.load().getFirst().transform());
        assertEquals(new Transform(90, 100), scene.load().getLast().transform());
        var firstChild = scene.load().getFirst().children().getFirst();
        scene.movePositions(List.of(new PositionChange(firstChild, new Transform(3, 4), false)));
        var child = source.load().getFirst().children().getFirst();
        source.movePositions(List.of(new PositionChange(child, new Transform(5, 6), false)));
        assertEquals(
                new Transform(3, 4), scene.load().getFirst().children().getFirst().transform());
        assertTrue(
                scene.load().getFirst().children().getFirst().positionInheritance().overridden());
        assertEquals(new Transform(5, 6), scene.load().getLast().children().getFirst().transform());
    }

    @Test
    void prefabHistoryRejectsAnExternalChangeWithoutOverwritingIt() throws Exception {
        var library = new ProjectPrefabFiles(project);
        var asset = library.create("Rig");
        var source = library.open(asset);
        var root = source.load().getFirst();
        var history = new DocumentHistory(source);
        history.execute(() ->
                source.movePositions(
                        List.of(new PositionChange(root, new Transform(2, 3), false))));
        var path = project.resolve("prefabs").resolve(asset.id() + ".json");
        var json = new ObjectMapper();
        var external = (ObjectNode) json.readTree(path.toFile());
        external.put("future", "external");
        Files.writeString(path, json.writeValueAsString(external));
        var bytes = Files.readAllBytes(path);
        assertThrows(IllegalStateException.class, history::undo);
        assertArrayEquals(bytes, Files.readAllBytes(path));
        assertTrue(history.canUndo());
    }

    @Test
    void extractsOneSourceAndResolvesStableObjectsInEachInstance() throws Exception {
        var arena = ProjectSceneFiles.create(project, "Lab");
        arena.add(null, "wall", "Wall");
        arena.add("wall", "sensor", "Left sensor");
        var t = new Transform(7, 12);
        arena.edit(arena.load().getFirst().children().getFirst(), "Left sensor", t);
        arena.add("sensor", "ray", "Ray");
        var original = arena.createPrefab("sensor", "Sensor").getFirst().children().getFirst();
        var prefab = original.prefab().asset();
        assertTrue(original.prefab().root());
        assertEquals("sensor", original.id());
        assertEquals("Left sensor", original.name());
        assertEquals(t, original.transform());
        assertEquals("ray", original.children().getFirst().id());
        assertFalse(original.children().getFirst().prefab().root());
        var source = arena.loadPrefab(prefab);
        assertEquals(Transform.IDENTITY, source.transform());
        assertNull(source.prefab());
        var otherArena = ProjectSceneFiles.create(project, "Hall");
        var other = otherArena.instantiatePrefab(null, "probe", prefab).getFirst();
        var childId = other.children().getFirst().id();
        assertNotEquals("ray", childId);
        assertEquals(List.of(prefab), otherArena.prefabs());
        var child = source.children().getFirst();
        arena.editPrefab(prefab, child, "Beam", new Transform(2, 3), Map.of());
        var reopened = ProjectSceneFiles.list(project);
        var hall =
                reopened.stream()
                        .filter(a -> a.name().equals("Hall"))
                        .findFirst()
                        .orElseThrow()
                        .load()
                        .getFirst();
        assertEquals("Beam", hall.children().getFirst().name());
        assertEquals(childId, hall.children().getFirst().id());
        assertEquals(2, hall.children().getFirst().transform().x());
        assertEquals(
                "Beam", arena.load().getFirst().children().getFirst().children().getFirst().name());
        assertEquals(t, arena.load().getFirst().children().getFirst().transform());
        assertTrue(otherArena.remove("probe").isEmpty());
        assertEquals(source.id(), arena.loadPrefab(prefab).id());
    }

    @Test
    void rejectedPrefabEditsPreserveTheArenaAndSource() throws Exception {
        var arena = ProjectSceneFiles.create(project, "Board");
        arena.add(null, "base", "Base");
        arena.add("base", "lamp", "Lamp");
        arena.add(null, "other", "Other");
        var linked = arena.createPrefab("lamp", "Lamp").getFirst().children().getFirst();
        var file = project.resolve("scenes/Board.json");
        var before = Files.readString(file);
        assertThrows(IllegalArgumentException.class, () -> arena.createPrefab("other", "lamp"));
        assertThrows(IllegalArgumentException.class, () -> arena.createPrefab("base", "Nested"));
        assertThrows(IllegalArgumentException.class, () -> arena.add("lamp", "x", "X"));
        assertThrows(IllegalArgumentException.class, () -> arena.detach("lamp", "Blink"));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        arena.edit(
                                linked,
                                "Changed",
                                linked.transform(),
                                Map.of(new PropertyKey("B", "x"), 1)));
        assertThrows(
                IllegalArgumentException.class,
                () -> arena.instantiatePrefab(null, "lamp", linked.prefab().asset()));
        assertEquals(List.of(linked.prefab().asset()), arena.prefabs());
        assertEquals(before, Files.readString(file));
        Files.move(
                project.resolve("prefabs/" + linked.prefab().asset().id() + ".json"),
                project.resolve("hidden.json"));
        assertThrows(UncheckedIOException.class, arena::composition);
        assertEquals(before, Files.readString(file));
    }

    @Test
    void reordersAuthoredAndPrefabInstanceBehavioursWithoutLosingTheirFields() throws Exception {
        Files.writeString(
                project.resolve("prometeu.json"), "{\"language\":\"fixture\",\"target\":\"Game\"}");
        var provider =
                new ArenaBehaviourProvider() {
                    @Override
                    public String language() {
                        return "fixture";
                    }

                    @Override
                    public Map<String, Schema> discover(Path root, int stdlib, String target) {
                        return Map.of(
                                "LocalA",
                                new Schema("LocalADef", Map.of()),
                                "LocalB",
                                new Schema("LocalBDef", Map.of()));
                    }
                };
        var schemas = Files.createDirectories(project.resolve("behaviours"));
        for (var type : List.of("First", "Second", "Third", "LocalA", "LocalB")) {
            Files.writeString(
                    schemas.resolve(type + ".json"),
                    "{\"fields\":[{\"id\":\"value\",\"type\":\"int\",\"default\":0}]}");
        }
        var file = Files.createDirectories(project.resolve("scenes")).resolve("Lab.json");
        Files.writeString(
                file,
                """
                {"gameObjects":[{"id":"a","name":"Panel","behaviours":["First","Second","Third"],
                 "behaviourProperties":{"First":{"value":7},"Second":{"future":"keep"}},"other":"retained"}]}
                """);
        var arena = ProjectSceneFiles.list(project, provider).getFirst();
        var original = arena.load().getFirst();
        var moved = arena.moveBehaviour(original, "First", 2).getFirst();
        assertEquals(List.of("Second", "Third", "First"), moved.behaviours());
        var before = Files.readString(file);
        assertThrows(IllegalStateException.class, () -> arena.moveBehaviour(original, "First", -1));
        assertThrows(IllegalArgumentException.class, () -> arena.moveBehaviour(moved, "First", 1));
        assertEquals(before, Files.readString(file));
        var mapper = new ObjectMapper();
        var stored = mapper.readTree(file.toFile()).at("/gameObjects/0");
        assertEquals(7, stored.at("/behaviourProperties/First/value").intValue());
        assertEquals("keep", stored.at("/behaviourProperties/Second/future").textValue());
        assertEquals("retained", stored.path("other").textValue());

        var instance = arena.createPrefab("a", "Panel").getFirst();
        var asset = instance.prefab().asset();
        var secondInstance = arena.instantiatePrefab(null, "b", asset).getLast();
        arena.attach("a", "LocalA");
        instance = arena.attach("a", "LocalB").getFirst();
        assertEquals(List.of("LocalA", "LocalB"), instance.instanceBehaviours());
        arena.moveBehaviour(instance, "LocalB", -1);
        assertEquals(List.of("LocalB", "LocalA"), arena.load().getFirst().instanceBehaviours());
        assertTrue(arena.load().getLast().instanceBehaviours().isEmpty());
        assertThrows(
                IllegalArgumentException.class,
                () -> arena.moveBehaviour(arena.load().getFirst(), "First", -1));

        var prefab = new ProjectPrefabFiles(project, provider).open(asset);
        var source = prefab.load().getFirst();
        prefab.moveBehaviour(source, "First", -2);
        assertEquals(List.of("First", "Second", "Third"), prefab.load().getFirst().behaviours());
        assertEquals(
                List.of("First", "Second", "Third", "LocalB", "LocalA"),
                arena.load().getFirst().behaviours());
        assertEquals(List.of("First", "Second", "Third"), arena.load().getLast().behaviours());
        assertEquals(secondInstance.id(), arena.load().getLast().id());
    }

    @Test
    void detachesOnlyTheSelectedLocalBehaviourAndItsSavedFields() throws Exception {
        var file = Files.createDirectories(project.resolve("scenes")).resolve("Lab.json");
        Files.writeString(
                file,
                """
                {"gameObjects":[{"id":"a","name":"Panel","behaviours":["Motor","Legacy","Scanner"],
                 "behaviourProperties":{"Legacy":{"delay":8,"unknown":1},"Motor":{"power":2}},
                 "children":[{"id":"b","name":"Child","behaviours":["Legacy"],"behaviourProperties":{"Legacy":{"delay":9}}}]}]}
                """);
        var arena = ProjectSceneFiles.list(project).getFirst();
        var panel = arena.detach("a", "Legacy").getFirst();
        assertEquals(List.of("Motor", "Scanner"), panel.behaviours());
        assertEquals(List.of("Legacy"), panel.children().getFirst().behaviours());
        var mapper = new ObjectMapper();
        var stored = mapper.readTree(file.toFile()).at("/gameObjects/0");
        assertFalse(stored.path("behaviourProperties").has("Legacy"));
        assertEquals(2, stored.at("/behaviourProperties/Motor/power").intValue());
        assertEquals(9, stored.at("/children/0/behaviourProperties/Legacy/delay").intValue());
        var before = Files.readString(file);
        assertThrows(IllegalStateException.class, () -> arena.detach("a", "Legacy"));
        assertEquals(before, Files.readString(file));
        arena.detach("b", "Legacy");
        var child = mapper.readTree(file.toFile()).at("/gameObjects/0/children/0");
        assertFalse(child.has("behaviours"));
        assertFalse(child.has("behaviourProperties"));
        assertTrue(
                arena.composition()
                        .arena()
                        .gameObjects()
                        .getFirst()
                        .children()
                        .getFirst()
                        .behaviours()
                        .isEmpty());
    }

    @Test
    void instanceFieldsFollowTheirSourceUntilExplicitlySetAndReset() throws Exception {
        var schemas = Files.createDirectories(project.resolve("behaviours"));
        Files.writeString(
                schemas.resolve("Blink.json"),
                """
                {"fields":[{"id":"ticks","type":"int","min":1,"default":30},{"id":"power","type":"int","default":1}]}
                """);
        var file = Files.createDirectories(project.resolve("scenes")).resolve("Lab.json");
        Files.writeString(
                file,
                """
                {"gameObjects":[{"id":"rig","name":"Panel","children":[{"id":"bulb","name":"Lamp",
                    "behaviours":["Blink"],"behaviourProperties":{"Blink":{"ticks":5}}}]}]}
                """);
        var arena = ProjectSceneFiles.list(project).getFirst();
        var prefab = arena.createPrefab("rig", "Panel").getFirst().prefab().asset();
        var second =
                arena.instantiatePrefab(null, "another", prefab).getLast().children().getFirst();
        var ticks = new PropertyKey("Blink", "ticks");
        var power = new PropertyKey("Blink", "power");
        var edited =
                arena.edit(second, second.name(), second.transform(), Map.of(ticks, 20, power, 3))
                        .getLast()
                        .children()
                        .getFirst();
        assertNotEquals("bulb", edited.id());
        var mapper = new ObjectMapper();
        assertEquals(
                20,
                mapper.readTree(file.toFile())
                        .at("/gameObjects/1/fieldOverrides/bulb/Blink/ticks")
                        .intValue());
        var child = arena.loadPrefab(prefab).children().getFirst();
        arena.editPrefab(prefab, child, "Renamed", child.transform(), Map.of(ticks, 20));
        var current = arena.composition().arena().gameObjects().getLast().children().getFirst();
        assertEquals(edited.id(), current.id());
        assertEquals(
                current.properties().get(ticks).value(),
                current.properties().get(ticks).inheritedValue());
        assertTrue(current.properties().get(ticks).overridden());
        assertThrows(
                IllegalStateException.class,
                () ->
                        arena.edit(
                                edited,
                                edited.name(),
                                edited.transform(),
                                Map.of(),
                                Set.of(ticks)));
        var inherited =
                arena.edit(current, current.name(), current.transform(), Map.of(), Set.of(ticks))
                        .getLast()
                        .children()
                        .getFirst();
        assertFalse(inherited.properties().get(ticks).overridden());
        assertEquals(3, inherited.properties().get(power).value());
        child = arena.loadPrefab(prefab).children().getFirst();
        arena.editPrefab(prefab, child, child.name(), child.transform(), Map.of(ticks, 8));
        var reopened = ProjectSceneFiles.list(project).getFirst().load();
        assertEquals(8, reopened.getLast().children().getFirst().properties().get(ticks).value());
        assertEquals(1, reopened.getFirst().children().getFirst().properties().get(power).value());
        var last = reopened.getLast().children().getFirst();
        arena.edit(last, last.name(), last.transform(), Map.of(), Set.of(power));
        assertFalse(mapper.readTree(file.toFile()).at("/gameObjects/1").has("fieldOverrides"));
    }

    @Test
    void restoringAnInheritedAttachmentUsesTheCurrentSourceAndKeepsOtherOverrides()
            throws Exception {
        var schemas = Files.createDirectories(project.resolve("behaviours"));
        for (String type : List.of("Pulse", "Motor"))
            Files.writeString(
                    schemas.resolve(type + ".json"),
                    "{\"fields\":[{\"id\":\"ticks\",\"type\":\"int\",\"default\":5}]}");
        var file = Files.createDirectories(project.resolve("scenes")).resolve("Panel.json");
        Files.writeString(
                file,
                """
                {"gameObjects":[{"id":"root","name":"Panel","children":[{"id":"lamp","name":"Light","behaviours":["Pulse","Motor"]}]}]}
                """);
        var arena = ProjectSceneFiles.list(project).getFirst();
        var prefab = arena.createPrefab("root", "Panel").getFirst().prefab().asset();
        var lamp = arena.instantiatePrefab(null, "another", prefab).getLast().children().getFirst();
        var pulse = new PropertyKey("Pulse", "ticks");
        var motor = new PropertyKey("Motor", "ticks");
        var edited =
                arena.edit(lamp, lamp.name(), lamp.transform(), Map.of(pulse, 20, motor, 3))
                        .getLast()
                        .children()
                        .getFirst();
        arena.setInheritedBehaviourRemoved(edited, "Pulse", true);
        arena = ProjectSceneFiles.list(project).getFirst();
        var roots = arena.composition().arena().gameObjects();
        var removed = roots.getLast().children().getFirst();
        assertEquals(List.of("Pulse", "Motor"), removed.declaredBehaviours());
        assertEquals(List.of("Motor"), removed.behaviours());
        assertFalse(removed.properties().containsKey(pulse));
        assertEquals(
                List.of("Pulse", "Motor"), roots.getFirst().children().getFirst().behaviours());
        var source = arena.loadPrefab(prefab).children().getFirst();
        arena.editPrefab(prefab, source, source.name(), source.transform(), Map.of(pulse, 8));
        var restored =
                arena.setInheritedBehaviourRemoved(removed, "Pulse", false)
                        .getLast()
                        .children()
                        .getFirst();
        assertEquals(List.of("Pulse", "Motor"), restored.behaviours());
        assertEquals(8, restored.properties().get(pulse).value());
        assertFalse(restored.properties().get(pulse).overridden());
        assertEquals(3, restored.properties().get(motor).value());
        var entry = new ObjectMapper().readTree(file.toFile()).at("/gameObjects/1");
        assertFalse(entry.has("removedBehaviours"));
        assertFalse(entry.at("/fieldOverrides/lamp").has("Pulse"));
    }

    @Test
    void resolvingLayersRestoresTheImmediateSource() throws Exception {
        var mapper = new ObjectMapper();
        var empty = mapper.createObjectNode();
        var variant = mapper.readTree("{\"fieldOverrides\":{\"lamp\":{\"Blink\":{\"ticks\":20}}}}");
        var instance = mapper.readTree("{\"fieldOverrides\":{\"lamp\":{\"Blink\":{\"ticks\":8}}}}");
        var ticks = new PropertyKey("Blink", "ticks");
        var field = new IntegerField(Map.of(), 1, 30);
        var base = Map.of(ticks, new IntegerProperty(field, 5));
        var slow = PrefabFieldOverrides.resolve(variant, "lamp", base);
        assertEquals(8, PrefabFieldOverrides.resolve(instance, "lamp", slow).get(ticks).value());
        assertEquals(
                20,
                PrefabFieldOverrides.resolve(instance, "lamp", slow).get(ticks).inheritedValue());
        assertEquals(20, PrefabFieldOverrides.resolve(empty, "lamp", slow).get(ticks).value());
        assertEquals(5, PrefabFieldOverrides.resolve(empty, "lamp", base).get(ticks).value());
    }

    @Test
    void behaviourSchemaIsSharedButOverridesBelongToTheSelectedObject() throws Exception {
        var schema = Files.createDirectories(project.resolve("behaviours")).resolve("Scanner.json");
        Files.writeString(
                schema,
                """
                {"fields":[{"id":"range","type":"int","min":0,"default":9},
                           {"id":"delay","type":"int","min":0,"default":3}]}
                """);
        var file = Files.createDirectories(project.resolve("scenes")).resolve("Lab.json");
        Files.writeString(
                file,
                """
                {"gameObjects":[{"id":"a","name":"A","behaviours":["Scanner","Beacon"],
                  "behaviourProperties":{"Scanner":{"future":"keep"},"Beacon":{"color":"red"}},
                  "children":[{"id":"b","name":"B","behaviours":["Scanner"]}]}]}
                """);
        var arena = ProjectSceneFiles.list(project).getFirst();
        var first = arena.load().getFirst();
        var range = new PropertyKey("Scanner", "range");
        var delay = new PropertyKey("Scanner", "delay");
        assertEquals(List.of(range, delay), List.copyOf(first.properties().keySet()));
        assertEquals(9, first.properties().get(range).value());
        arena.edit(first, "A", first.transform(), Map.of(delay, 7));
        arena.edit(first, "A", first.transform(), Map.of(range, 0));
        var reopened = ProjectSceneFiles.list(project).getFirst().load().getFirst();
        assertEquals(0, reopened.properties().get(range).value());
        assertEquals(7, reopened.properties().get(delay).value());
        assertEquals(9, reopened.children().getFirst().properties().get(range).value());
        var before = Files.readString(file);
        assertThrows(
                IllegalStateException.class,
                () -> arena.edit(first, "Stale", first.transform(), Map.of(range, 1)));
        assertThrows(
                IllegalArgumentException.class,
                () -> arena.edit(reopened, "Invalid", first.transform(), Map.of(range, -1)));
        assertEquals(before, Files.readString(file));
        arena.edit(reopened, "A", first.transform(), Map.of(range, 9));
        var object = new ObjectMapper().readTree(file.toFile()).path("gameObjects").get(0);
        assertFalse(object.path("behaviourProperties").path("Scanner").has("range"));
        assertEquals("keep", object.at("/behaviourProperties/Scanner/future").textValue());
        assertEquals("red", object.at("/behaviourProperties/Beacon/color").textValue());
        assertFalse(object.at("/children/0").has("behaviourProperties"));
    }

    @Test
    void deletionChecksTheStoredArenaAndRemovesOnlyTheSelectedSubtree() throws Exception {
        var arena = ProjectSceneFiles.create(project, "Workshop");
        var other = ProjectSceneFiles.create(project, "Other");
        assertTrue(arena.load().isEmpty());
        var secondHandle =
                ProjectSceneFiles.list(project).stream()
                        .filter(a -> a.name().equals("Workshop"))
                        .findFirst()
                        .orElseThrow();
        secondHandle.add(null, "keep", "Robot");
        secondHandle.add(null, "remove", "Robot");
        secondHandle.add("remove", "sensor", "Sensor");
        var file = project.resolve("scenes/Workshop.json");
        var before = Files.readString(file);
        assertFalse(arena.deleteIfEmpty());
        assertEquals(before, Files.readString(file));
        assertEquals(List.of("keep"), arena.remove("remove").stream().map(GameObject::id).toList());
        assertEquals(List.of("keep"), secondHandle.load().stream().map(GameObject::id).toList());
        assertFalse(arena.deleteIfEmpty());
        assertTrue(arena.remove("keep").isEmpty());
        assertTrue(arena.deleteIfEmpty());
        assertFalse(Files.exists(file));
        assertEquals(
                List.of(other.name()),
                ProjectSceneFiles.list(project).stream().map(a -> a.name()).toList());
    }

    @Test
    void createsOrdersAndReparentsSubtreesWithoutChangingIdentityOrLocalTransform()
            throws Exception {
        var arena = ProjectSceneFiles.create(project, "Workshop");
        assertThrows(
                UncheckedIOException.class, () -> ProjectSceneFiles.create(project, "Workshop"));
        assertThrows(
                IllegalArgumentException.class,
                () -> ProjectSceneFiles.create(project, "../Outside"));
        arena.add(null, "room", "Room");
        arena.add(null, "robot", "Robot");
        var robot = arena.add("robot", "tool", "Tool").get(1);
        var transform = new Transform(14, -3);
        arena.edit(robot, "Player", transform);
        var roots = arena.move("robot", "room", Placement.BEFORE);
        assertEquals(List.of("robot", "room"), roots.stream().map(GameObject::id).toList());
        var nested = arena.move("robot", "room", Placement.CHILD).getFirst().children().getFirst();
        assertEquals("Player", nested.name());
        assertEquals(transform, nested.transform());
        assertEquals("tool", nested.children().getFirst().id());
        var path = project.resolve("scenes/Workshop.json");
        var storedTransform =
                new ObjectMapper()
                        .readTree(path.toFile())
                        .at("/gameObjects/0/children/0/transform");
        assertTrue(storedTransform.isObject());
        assertFalse(storedTransform.has("rotation"));
        assertFalse(storedTransform.has("scaleX"));
        assertFalse(storedTransform.has("scaleY"));
        var before = Files.readString(path);
        assertThrows(
                IllegalArgumentException.class, () -> arena.move("room", "tool", Placement.CHILD));
        assertThrows(IllegalArgumentException.class, () -> arena.add("room", "robot", "Duplicate"));
        assertEquals(before, Files.readString(path));
        arena.move("robot", null, Placement.CHILD);
        var loaded = ProjectSceneFiles.list(project).getFirst().load();
        assertEquals(nested, loaded.get(1));
        assertTrue(loaded.getFirst().children().isEmpty());
    }

    @Test
    void editsLegacyDescriptorsPreservingUnknownFieldsAndDetectsAStaleInspector() throws Exception {
        var path = Files.createDirectories(project.resolve("scenes")).resolve("Legacy.json");
        Files.writeString(
                path,
                """
                {"future":true,"gameObjects":[{"id":"robot","name":"Robot","behaviours":["PulseTool"],
                  "extra":4,"transform":{"futureAxis":7,"x":2.5,"y":-3.5,"rotation":"legacy","scaleX":2,"scaleY":null}}]}
                """);
        var arena = ProjectSceneFiles.list(project).getFirst();
        var original = arena.load().getFirst();
        assertEquals(new Transform(2, -4), original.transform());
        assertTrue(Files.readString(path).contains("-3.5"));
        arena.edit(original, "Player", new Transform(20, 0));
        assertThrows(
                IllegalStateException.class,
                () -> arena.edit(original, "Stale", Transform.IDENTITY));
        var json = new ObjectMapper().readTree(path.toFile());
        var robot = json.get("gameObjects").get(0);
        assertTrue(json.get("future").booleanValue());
        assertEquals(4, robot.get("extra").intValue());
        assertEquals(7, robot.get("transform").get("futureAxis").intValue());
        assertEquals("legacy", robot.at("/transform/rotation").textValue());
        assertEquals(2, robot.at("/transform/scaleX").intValue());
        assertTrue(robot.at("/transform/scaleY").isNull());
        assertTrue(robot.at("/transform/position/x").isInt());
        assertTrue(robot.at("/transform/position/y").isInt());
        assertEquals(20, robot.at("/transform/position/x").intValue());
        assertEquals(0, robot.at("/transform/position/y").intValue());
        assertFalse(robot.get("transform").has("x"));
        assertFalse(robot.get("transform").has("y"));
        assertEquals(List.of("PulseTool"), arena.load().getFirst().behaviours());
    }
}
