package p.studio.ui.javafx.arenas;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import p.studio.api.assets.AssetReference;
import p.studio.api.assets.GlyphBanks;
import p.studio.api.project.EditorScene;
import p.studio.api.project.GameObjectDocument;
import p.studio.api.session.ProjectSession;

class SceneViewSnapshotTest {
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

    private static EditorScene scene(String name, EditorScene.GameObject root, UUID bank) {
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
                                                    Map.of(),
                                                    true,
                                                    List.of());
                                    case "bankOptions" ->
                                            List.of(
                                                    new GameObjectDocument.BankOption(
                                                            bank, "bank", "glyph_bank", List.of()));
                                    default -> throw new AssertionError(method.getName());
                                });
    }
}
