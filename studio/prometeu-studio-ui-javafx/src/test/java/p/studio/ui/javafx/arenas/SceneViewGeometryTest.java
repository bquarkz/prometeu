package p.studio.ui.javafx.arenas;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import p.studio.api.project.EditorScene;

class SceneViewGeometryTest {
    @Test
    void cameraGuideFindsNestedCameraObjectsAcrossScenes() {
        var camera =
                new EditorScene.GameObject(
                        "camera",
                        "Camera",
                        new EditorScene.Transform(4, 5),
                        List.of("Camera2D"),
                        List.of(),
                        Map.of());
        var root =
                new EditorScene.GameObject(
                        "root",
                        "Root",
                        new EditorScene.Transform(1, 2),
                        List.of(),
                        List.of(camera),
                        Map.of());
        var found = new HashSet<SceneViewGeometry.Key>();
        SceneViewPanel.collectCameras("room", root, found);
        SceneViewPanel.collectCameras("prefab", root, found);
        assertEquals(
                Set.of(
                        new SceneViewGeometry.Key("room", "camera"),
                        new SceneViewGeometry.Key("prefab", "camera")),
                found);
    }

    @Test
    void pickingUsesUnattenuatedAlphaOrderingAndOnlyActiveScene() {
        var bottom = sprite("a", "bottom", 0, 0, new int[] {0xff010203, 0x01000000}, 1, 0, 1);
        var top = sprite("a", "top", 0, 0, new int[] {0, 0xff010203}, 1, 1, 2);
        var foreign = sprite("b", "foreign", 0, 0, new int[] {0xff010203, 0xff010203}, 3, 0, 3);
        var sprites = SceneViewGeometry.ordered(List.of(top, foreign, bottom));
        assertEquals(
                List.of("bottom"),
                SceneViewGeometry.at(sprites, "a", 0, 0).stream()
                        .map(s -> s.key().object())
                        .toList());
        assertEquals(
                List.of("top", "bottom"),
                SceneViewGeometry.at(sprites, "a", 1, 0).stream()
                        .map(s -> s.key().object())
                        .toList());
        assertTrue(SceneViewGeometry.at(sprites, "a", 2, 0).isEmpty());
    }

    @Test
    void selectionDistinguishesIntersectionFromContainmentAndAvoidsOverflow() {
        var sprite = sprite("a", "edge", Integer.MAX_VALUE, -2, new int[] {-1, -1}, 0, 0, 0);
        var bounds =
                new SceneViewGeometry.Bounds(
                        (long) Integer.MAX_VALUE + 1, -2, (long) Integer.MAX_VALUE + 2, -1);
        assertEquals(1, SceneViewGeometry.in(List.of(sprite), "a", bounds, false).size());
        assertTrue(SceneViewGeometry.in(List.of(sprite), "a", bounds, true).isEmpty());
    }

    private static SceneViewGeometry.Sprite sprite(
            String scene,
            String id,
            int x,
            int y,
            int[] pixels,
            int layer,
            int priority,
            long order) {
        return new SceneViewGeometry.Sprite(
                new SceneViewGeometry.Key(scene, id), x, y, 2, 1, pixels, layer, priority, order);
    }
}
