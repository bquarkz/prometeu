package p.studio.api.project;

import java.util.Optional;

/** Validates the finite runtime layout of a sparse authored tilemap. */
public final class SceneTilemapLayout {
    private SceneTilemapLayout() {}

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
}
