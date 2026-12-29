package p.studio.compiler.pbs;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import p.studio.api.project.EditorScene;

class SceneTilemapBindingTest {
    @Test
    void acceptsIndependentSlotsAndAllEightLayers() {
        var bindings =
                IntStream.range(0, 8)
                        .mapToObj(layer -> new EditorScene.TilemapBinding(3, layer, -12, 17))
                        .toList();
        var scene =
                new EditorScene.Composition(
                        new EditorScene.Arena(List.of()),
                        Map.of(),
                        true,
                        List.of(),
                        List.of(),
                        bindings);
        assertEquals(bindings, scene.tilemaps());
    }

    @Test
    void rejectsInvalidSlotsLayersAndDuplicateLayers() {
        assertThrows(
                IllegalArgumentException.class, () -> new EditorScene.TilemapBinding(-1, 0, 0, 0));
        assertThrows(
                IllegalArgumentException.class, () -> new EditorScene.TilemapBinding(0, 8, 0, 0));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new EditorScene.Composition(
                                new EditorScene.Arena(List.of()),
                                Map.of(),
                                true,
                                List.of(),
                                List.of(),
                                List.of(
                                        new EditorScene.TilemapBinding(0, 0, 0, 0),
                                        new EditorScene.TilemapBinding(1, 0, 0, 0))));
    }
}
