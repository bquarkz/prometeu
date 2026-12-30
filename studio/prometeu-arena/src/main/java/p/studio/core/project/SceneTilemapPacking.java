package p.studio.core.project;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import p.packer.messages.assets.ScenePackLayerRequest;
import p.packer.messages.assets.ScenePackRequest;
import p.packer.messages.assets.ScenePackTileRequest;
import p.studio.api.project.SceneTilemap;
import p.studio.api.project.SceneTilemapLayout;
import p.studio.api.project.SceneTilemapLayout.Layout;

/** Converts sparse Scene authoring into the packer's finite TMAP request. */
public final class SceneTilemapPacking {
    private static final ScenePackTileRequest EMPTY =
            new ScenePackTileRequest(false, 0, 0, false, false);

    private SceneTilemapPacking() {}

    public record Prepared(int layer, int x, int y, ScenePackRequest request) {}

    public static Optional<Layout> layout(SceneTilemap map, long maxCells) {
        return SceneTilemapLayout.layout(map, maxCells);
    }

    /** The caller supplies its actual allocation budget, checked before creating the matrix. */
    public static Optional<Prepared> prepare(SceneTilemap map, long maxCells) {
        var layout = SceneTilemapLayout.layout(map, maxCells).orElse(null);
        if (layout == null) return Optional.empty();
        int width = layout.width(), height = layout.height(), count = layout.cells();
        var cells = new ArrayList<>(Collections.nCopies((int) count, EMPTY));
        for (var cell : map.cells()) {
            int index =
                    Math.toIntExact(
                            ((long) cell.y() - layout.minY()) * width
                                    + (long) cell.x()
                                    - layout.minX());
            cells.set(
                    index,
                    new ScenePackTileRequest(
                            true, 0, 0, cell.flipX(), cell.flipY(), cell.palette(), cell.tile()));
        }
        var layer =
                new ScenePackLayerRequest(
                        true,
                        0,
                        map.tileSize(),
                        map.parallaxX(),
                        map.parallaxY(),
                        (int) width,
                        (int) height,
                        cells,
                        map.glyphBank().toString());
        return Optional.of(
                new Prepared(
                        map.layer(),
                        layout.x(),
                        layout.y(),
                        new ScenePackRequest(1, List.of(layer))));
    }
}
