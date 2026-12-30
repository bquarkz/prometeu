package p.studio.ui.javafx.arenas;

import static org.junit.jupiter.api.Assertions.*;

import java.io.UncheckedIOException;
import java.lang.reflect.Proxy;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import p.studio.api.assets.AssetReference;
import p.studio.api.assets.GlyphBanks;
import p.studio.api.project.ArenaBehaviourProvider.Schema;
import p.studio.api.project.EditorScene;
import p.studio.api.project.GameObjectDocument;
import p.studio.api.project.SceneTilemap;
import p.studio.api.project.SceneTilemap.Cell;
import p.studio.api.session.ProjectSession;

class SceneViewSnapshotTest {
    @Test
    void onlyKnownDocumentFailuresBecomeAuthoringProblems() {
        assertEquals(
                "documentMissing",
                AuthoringIssue.documentFailure(
                        new UncheckedIOException(new NoSuchFileException("scene.json"))));
        assertNull(AuthoringIssue.documentFailure(new IllegalStateException("unexpected")));
    }

    @Test
    void projectionUsesParentPositionPivotPublishedPixelsAndSceneOrder() {
        var id = UUID.randomUUID();
        var bank =
                new GlyphBanks.Bank(
                        AssetReference.forAssetUuid(id.toString()),
                        "Bank",
                        Path.of("/assets/bank"),
                        8,
                        1,
                        10,
                        true);
        var tileField =
                new EditorScene.BehaviourReferenceField(
                        null, false, null, EditorScene.BankRoute.TILE);
        var paletteField =
                new EditorScene.BehaviourReferenceField(
                        null, false, null, EditorScene.BankRoute.PALETTE);
        var scalar = new EditorScene.IntegerField(Map.of(), 0, 0);
        var vector = new EditorScene.Vector2Field(-100, 100, new EditorScene.Vector2(0, 0));
        var sprite =
                new EditorScene.GameObject(
                        "sprite",
                        "Sprite",
                        new EditorScene.Transform(3, 5),
                        List.of("SpriteRenderer"),
                        List.of(),
                        Map.of(
                                new EditorScene.PropertyKey("SpriteRenderer", "layer"),
                                new EditorScene.IntegerProperty(scalar, 1),
                                new EditorScene.PropertyKey("SpriteRenderer", "priority"),
                                new EditorScene.IntegerProperty(scalar, 2)),
                        null,
                        List.of("SpriteRenderer"),
                        List.of(),
                        Map.of(
                                new EditorScene.PropertyKey("SpriteRenderer", "tile"),
                                        new EditorScene.BehaviourReferenceProperty(
                                                tileField,
                                                EditorScene.BehaviourReferenceTarget.member(
                                                        id, "tile")),
                                new EditorScene.PropertyKey("SpriteRenderer", "palette"),
                                        new EditorScene.BehaviourReferenceProperty(
                                                paletteField,
                                                EditorScene.BehaviourReferenceTarget.member(
                                                        id, "palette"))),
                        Map.of(
                                new EditorScene.PropertyKey("SpriteRenderer", "pivot"),
                                new EditorScene.Vector2Property(
                                        vector, new EditorScene.Vector2(2, 1))));
        var parent =
                new EditorScene.GameObject(
                        "parent",
                        "Parent",
                        new EditorScene.Transform(10, -4),
                        List.of(),
                        List.of(sprite),
                        Map.of(),
                        null,
                        List.of(),
                        List.of(),
                        Map.of());
        var glyphs =
                (GlyphBanks)
                        Proxy.newProxyInstance(
                                GlyphBanks.class.getClassLoader(),
                                new Class<?>[] {GlyphBanks.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "list" -> List.of(bank);
                                            case "publishedPixels" ->
                                                    new GlyphBanks.Tile(
                                                            2, 1, new int[] {0x80112233, 0});
                                            default -> throw new AssertionError(method.getName());
                                        });
        var first = scene("first", parent, id);
        var second = scene("second", parent, id);
        var session =
                (ProjectSession)
                        Proxy.newProxyInstance(
                                ProjectSession.class.getClassLoader(),
                                new Class<?>[] {ProjectSession.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "listScenes" -> List.of(first, second);
                                            case "configuredScenePlay" -> Optional.empty();
                                            case "glyphBanks" -> Optional.of(glyphs);
                                            default -> throw new AssertionError(method.getName());
                                        });
        var prefab = SceneViewSnapshot.prefab("prefab-id", parent, first.bankOptions(), glyphs);
        assertTrue(prefab.errors().isEmpty(), prefab.errors().toString());
        assertEquals(1, prefab.sprites().size());
        assertEquals(
                new SceneViewGeometry.Key("prefab-id", "sprite"),
                prefab.sprites().getFirst().key());
        assertEquals(11, prefab.sprites().getFirst().x());
        assertEquals(0, prefab.sprites().getFirst().y());
        var result = SceneViewSnapshot.load(session);
        assertTrue(result.errors().isEmpty(), result.errors().toString());
        assertEquals(
                List.of("first", "second"),
                result.sprites().stream().map(item -> item.key().scene()).toList());
        var item = result.sprites().getFirst();
        assertEquals(11, item.x());
        assertEquals(0, item.y());
        assertArrayEquals(new int[] {0x80112233, 0}, item.pixels());
        assertEquals(1, item.layer());
        assertEquals(2, item.priority());
    }

    @Test
    void projectsTilemapCellsWithWorldOffsetAndFlips() {
        var id = UUID.randomUUID();
        var bank =
                new GlyphBanks.Bank(
                        AssetReference.forAssetUuid(id.toString()),
                        "Tiles",
                        Path.of("/assets/tiles"),
                        8,
                        1,
                        10,
                        true);
        var pixels = new int[64];
        pixels[0] = 0xff123456;
        var glyphs =
                (GlyphBanks)
                        Proxy.newProxyInstance(
                                GlyphBanks.class.getClassLoader(),
                                new Class<?>[] {GlyphBanks.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "list" -> List.of(bank);
                                            case "publishedPixels" ->
                                                    new GlyphBanks.Tile(8, 8, pixels);
                                            default -> throw new AssertionError(method.getName());
                                        });
        var cell = new Cell(-2, 1, "tile", "palette", true, true);
        var map = new SceneTilemap(UUID.randomUUID(), "Map", id, 8, 5, 3, -1, 1, 1, List.of(cell));
        var source = scene("first", sprite(id, "tile", "palette", List.of()), id, List.of(map));
        var session =
                (ProjectSession)
                        Proxy.newProxyInstance(
                                ProjectSession.class.getClassLoader(),
                                new Class<?>[] {ProjectSession.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "listScenes" -> List.of(source);
                                            case "configuredScenePlay" -> Optional.empty();
                                            case "glyphBanks" -> Optional.of(glyphs);
                                            default -> throw new AssertionError(method.getName());
                                        });
        var snapshot = SceneViewSnapshot.load(session);
        assertTrue(snapshot.errors().isEmpty(), snapshot.errors().toString());
        var result = snapshot.tilemaps().getFirst();
        assertEquals(8, result.x());
        assertEquals(0, result.y());
        assertEquals(5, result.layer());
        assertEquals(0xff123456, result.image().pixels()[63]);
        assertEquals(0, result.image().pixels()[0]);
    }

    @Test
    void incompleteSpritesAndIncompatibleFieldsAreAuthoringProblems() {
        var bank = UUID.randomUUID();
        var sprite = sprite(bank, null, "palette", List.of());
        var issue =
                new EditorScene.FieldIssue(
                        new EditorScene.PropertyKey("Motor", "speed"),
                        "\"old\"",
                        "integer",
                        "invalid value",
                        false);
        var child =
                new EditorScene.GameObject(
                        "child",
                        "Child",
                        EditorScene.Transform.IDENTITY,
                        List.of("Motor"),
                        List.of(),
                        Map.of(),
                        null,
                        List.of("Motor"),
                        List.of(),
                        Map.of(),
                        Map.of(),
                        List.of(issue));
        var root =
                new EditorScene.GameObject(
                        "root",
                        "Root",
                        EditorScene.Transform.IDENTITY,
                        List.of(),
                        List.of(sprite, child),
                        Map.of(),
                        null,
                        List.of(),
                        List.of());
        var result =
                SceneViewSnapshot.prefab(
                        "prefab",
                        root,
                        List.of(),
                        null,
                        Map.of(
                                "SpriteRenderer",
                                new Schema("Renderer", Map.of()),
                                "Motor",
                                new Schema("Motor", Map.of())));
        assertEquals(
                List.of("tileMissing", "fieldInvalid"),
                result.errors().stream().map(AuthoringIssue::code).toList());
        assertEquals("child", result.errors().getLast().objectId());
        assertTrue(result.sprites().isEmpty());
    }

    @Test
    void missingMembersAreDistinctAndOperationalFailuresAreNotAuthoringIssues() {
        var bank = UUID.randomUUID();
        var option =
                new GameObjectDocument.BankOption(
                        bank,
                        "bank",
                        "glyph_bank",
                        List.of(
                                new GameObjectDocument.MemberOption("tile", "tile", "tile"),
                                new GameObjectDocument.MemberOption(
                                        "palette", "palette", "palette")));
        assertEquals(
                "tileInvalid",
                SceneViewSnapshot.prefab(
                                "p",
                                sprite(bank, "other", "palette", List.of()),
                                List.of(option),
                                null)
                        .errors()
                        .getFirst()
                        .code());
        assertEquals(
                "paletteInvalid",
                SceneViewSnapshot.prefab(
                                "p",
                                sprite(bank, "tile", "other", List.of()),
                                List.of(option),
                                null)
                        .errors()
                        .getFirst()
                        .code());
        assertThrows(
                IllegalStateException.class,
                () ->
                        SceneViewSnapshot.prefab(
                                "p",
                                sprite(bank, "tile", "palette", List.of()),
                                List.of(option),
                                null));
        var glyphBank =
                new GlyphBanks.Bank(
                        AssetReference.forAssetUuid(bank.toString()),
                        "Bank",
                        Path.of("/assets/bank"),
                        8,
                        1,
                        10,
                        true);
        var glyphs =
                (GlyphBanks)
                        Proxy.newProxyInstance(
                                GlyphBanks.class.getClassLoader(),
                                new Class<?>[] {GlyphBanks.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "list" -> List.of(glyphBank);
                                            case "publishedPixels" ->
                                                    throw new GlyphBanks.PublishedResourceMissing(
                                                            GlyphBanks.PublishedResourceMissing
                                                                    .Route.PALETTE,
                                                            "not published");
                                            default -> throw new AssertionError(method.getName());
                                        });
        assertEquals(
                "paletteInvalid",
                SceneViewSnapshot.prefab(
                                "p",
                                sprite(bank, "tile", "palette", List.of()),
                                List.of(option),
                                glyphs)
                        .errors()
                        .getFirst()
                        .code());
    }

    private static EditorScene.GameObject sprite(
            UUID bank, String tile, String palette, List<EditorScene.FieldIssue> issues) {
        var tileField =
                new EditorScene.BehaviourReferenceField(
                        null, false, null, EditorScene.BankRoute.TILE);
        var paletteField =
                new EditorScene.BehaviourReferenceField(
                        null, false, null, EditorScene.BankRoute.PALETTE);
        var scalar = new EditorScene.IntegerField(Map.of(), 0, 0);
        var vector = new EditorScene.Vector2Field(0, 100, new EditorScene.Vector2(0, 0));
        return new EditorScene.GameObject(
                "sprite",
                "Sprite",
                EditorScene.Transform.IDENTITY,
                List.of("SpriteRenderer"),
                List.of(),
                Map.of(
                        new EditorScene.PropertyKey("SpriteRenderer", "layer"),
                        new EditorScene.IntegerProperty(scalar, 0),
                        new EditorScene.PropertyKey("SpriteRenderer", "priority"),
                        new EditorScene.IntegerProperty(scalar, 0)),
                null,
                List.of("SpriteRenderer"),
                List.of(),
                Map.of(
                        new EditorScene.PropertyKey("SpriteRenderer", "tile"),
                                new EditorScene.BehaviourReferenceProperty(
                                        tileField,
                                        tile == null
                                                ? new EditorScene.BehaviourReferenceTarget(null)
                                                : EditorScene.BehaviourReferenceTarget.member(
                                                        bank, tile)),
                        new EditorScene.PropertyKey("SpriteRenderer", "palette"),
                                new EditorScene.BehaviourReferenceProperty(
                                        paletteField,
                                        palette == null
                                                ? new EditorScene.BehaviourReferenceTarget(null)
                                                : EditorScene.BehaviourReferenceTarget.member(
                                                        bank, palette))),
                Map.of(
                        new EditorScene.PropertyKey("SpriteRenderer", "pivot"),
                        new EditorScene.Vector2Property(vector, new EditorScene.Vector2(0, 0))),
                issues);
    }

    @Test
    void failedSceneValidationIsIsolatedAndNotMisclassified() {
        var root =
                new EditorScene.GameObject(
                        "root",
                        "Root",
                        EditorScene.Transform.IDENTITY,
                        List.of(),
                        List.of(),
                        Map.of(),
                        null,
                        List.of(),
                        List.of());
        var good = scene("good", root, UUID.randomUUID());
        var bad =
                (EditorScene)
                        Proxy.newProxyInstance(
                                EditorScene.class.getClassLoader(),
                                new Class<?>[] {EditorScene.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "name" -> "bad";
                                            case "composition" ->
                                                    throw new IllegalStateException(
                                                            "service failure");
                                            default -> throw new AssertionError(method.getName());
                                        });
        var session =
                (ProjectSession)
                        Proxy.newProxyInstance(
                                ProjectSession.class.getClassLoader(),
                                new Class<?>[] {ProjectSession.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "listScenes" -> List.of(good, bad);
                                            case "configuredScenePlay", "glyphBanks" ->
                                                    Optional.empty();
                                            default -> throw new AssertionError(method.getName());
                                        });
        var snapshot = SceneViewSnapshot.load(session);
        assertEquals(2, snapshot.scenes().size());
        assertTrue(snapshot.errors().isEmpty());
        assertInstanceOf(IllegalStateException.class, snapshot.failures().get("bad"));
        assertNotNull(snapshot.scenes().getFirst().composition());
    }

    @Test
    void sourceAndOverrideIssuesKeepOccurrenceAndOrigin() {
        var asset = new EditorScene.Prefab(UUID.randomUUID(), "Prefab");
        var link = new EditorScene.PrefabLink(asset, "source", "instance", false);
        var key = new EditorScene.PropertyKey("Motor", "speed");
        var issues =
                List.of(
                        new EditorScene.FieldIssue(key, "bad", "int", "invalid", false),
                        new EditorScene.FieldIssue(key, "bad override", "int", "invalid", true));
        var object =
                new EditorScene.GameObject(
                        "occurrence",
                        "Object",
                        EditorScene.Transform.IDENTITY,
                        List.of("Motor"),
                        List.of(),
                        Map.of(),
                        link,
                        List.of("Motor"),
                        List.of(),
                        Map.of(),
                        Map.of(),
                        issues);
        var catalog = Map.of("Motor", new Schema("Motor", Map.of()));
        var result = SceneViewSnapshot.prefab("scene", object, List.of(), null, catalog);
        assertEquals(
                List.of("source", "override"),
                result.errors().stream().map(AuthoringIssue::origin).toList());
        assertEquals("occurrence", result.errors().getFirst().objectId());
        assertEquals(link, result.errors().getFirst().prefab());
        assertNotEquals(result.errors().getFirst().key(), result.errors().getLast().key());
    }

    private static EditorScene scene(String name, EditorScene.GameObject root, UUID bank) {
        return scene(name, root, bank, List.of());
    }

    private static EditorScene scene(
            String name, EditorScene.GameObject root, UUID bank, List<SceneTilemap> maps) {
        return (EditorScene)
                Proxy.newProxyInstance(
                        EditorScene.class.getClassLoader(),
                        new Class<?>[] {EditorScene.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "name" -> name;
                                    case "composition" ->
                                            new EditorScene.Composition(
                                                    new EditorScene.Arena(List.of(root)),
                                                    Map.of(
                                                            "SpriteRenderer",
                                                            new Schema(
                                                                    "SpriteRendererDef", Map.of())),
                                                    true,
                                                    List.of());
                                    case "authoredTilemaps" -> maps;
                                    case "bankOptions" ->
                                            List.of(
                                                    new GameObjectDocument.BankOption(
                                                            bank,
                                                            "bank",
                                                            "glyph_bank",
                                                            List.of(
                                                                    new GameObjectDocument
                                                                            .MemberOption(
                                                                            "tile", "tile", "tile"),
                                                                    new GameObjectDocument
                                                                            .MemberOption(
                                                                            "palette", "palette",
                                                                            "palette"))));
                                    default -> throw new AssertionError(method.getName());
                                });
    }
}
