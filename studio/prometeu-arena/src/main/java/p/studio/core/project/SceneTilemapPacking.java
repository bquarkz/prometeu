package p.studio.core.project;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import p.packer.messages.assets.ScenePackLayerRequest;
import p.packer.messages.assets.ScenePackRequest;
import p.packer.messages.assets.ScenePackTileRequest;
import p.studio.api.project.SceneTilemap;

/** Converts sparse Scene authoring into the packer's finite TMAP request. */
public final class SceneTilemapPacking {
    private static final ScenePackTileRequest EMPTY =
            new ScenePackTileRequest(false, 0, 0, false, false);

    private SceneTilemapPacking() {}

    public record Prepared(int layer, int x, int y, ScenePackRequest request) {}

    public record Layout(
            int layer, int x, int y, int width, int height, int minX, int minY, int cells) {}

    /** Verify area and world origin without allocating the dense matrix. */
    public static Optional<Layout> layout(SceneTilemap map, long maxCells) {
        if (maxCells < 0) throw new IllegalArgumentException("Negative tilemap budget");
        var bounds = map.bounds().orElse(null);
        if (bounds == null) return Optional.empty();
        long width = (long) bounds.maxX() - bounds.minX() + 1;
        long height = (long) bounds.maxY() - bounds.minY() + 1;
        long count;
        try {
            count = Math.multiplyExact(width, height);
        } catch (ArithmeticException tooLarge) {
            throw new IllegalArgumentException("Tilemap area is too large", tooLarge);
        }
        if (width > Integer.MAX_VALUE
                || height > Integer.MAX_VALUE
                || count > maxCells
                || count > Integer.MAX_VALUE)
            throw new IllegalArgumentException("Tilemap area exceeds the packing budget");
        try {
            int x =
                    Math.toIntExact(
                            Math.multiplyExact((long) map.x() + bounds.minX(), map.tileSize()));
            int y =
                    Math.toIntExact(
                            Math.multiplyExact((long) map.y() + bounds.minY(), map.tileSize()));
            return Optional.of(
                    new Layout(
                            map.layer(),
                            x,
                            y,
                            (int) width,
                            (int) height,
                            bounds.minX(),
                            bounds.minY(),
                            (int) count));
        } catch (ArithmeticException outsideWorld) {
            throw new IllegalArgumentException(
                    "Tilemap origin exceeds runtime coordinates", outsideWorld);
        }
    }

    /** The caller supplies its actual allocation budget, checked before creating the matrix. */
    public static Optional<Prepared> prepare(SceneTilemap map, long maxCells) {
        var layout = layout(map, maxCells).orElse(null);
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
