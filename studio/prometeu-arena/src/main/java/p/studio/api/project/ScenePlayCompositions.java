package p.studio.api.project;

import java.util.List;

/** Creates Play compositions from the Studio Arena catalog. */
public final class ScenePlayCompositions {
    private ScenePlayCompositions() {}

    public static ScenePlayComposition fromCatalog(List<EditorScene> catalog) {
        return new ScenePlayComposition(
                catalog.stream()
                        .map(arena -> new ScenePlayComposition.Row(arena.name(), true))
                        .toList());
    }
}
