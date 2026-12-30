package p.studio.api.project;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** A Scene-owned tilemap; cell coordinates are relative to its stable grid origin. */
public record SceneTilemap(
        UUID id,
        String name,
        UUID glyphBank,
        int tileSize,
        int layer,
        int x,
        int y,
        float parallaxX,
        float parallaxY,
        List<Cell> cells) {
    public record Cell(int x, int y, String tile, String palette, boolean flipX, boolean flipY) {
        public Cell {
            if (tile == null || tile.isBlank() || palette == null || palette.isBlank())
                throw new IllegalArgumentException("Expected tile and palette identities");
        }
    }

    public record Bounds(int minX, int minY, int maxX, int maxY) {}

    public SceneTilemap {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(glyphBank, "glyphBank");
        if (name == null || name.isBlank())
            throw new IllegalArgumentException("Expected tilemap name");
        if (tileSize != 8 && tileSize != 16 && tileSize != 32 && tileSize != 64 && tileSize != 128)
            throw new IllegalArgumentException("Invalid tile size");
        if (layer < 0 || layer > 7) throw new IllegalArgumentException("Invalid tilemap layer");
        if (!Float.isFinite(parallaxX)
                || !Float.isFinite(parallaxY)
                || parallaxX < 0
                || parallaxY < 0) throw new IllegalArgumentException("Invalid tilemap parallax");
        cells = List.copyOf(cells);
        var positions = new HashSet<Long>();
        for (var cell : cells) {
            long position = ((long) cell.x() << 32) | (cell.y() & 0xffffffffL);
            if (!positions.add(position))
                throw new IllegalArgumentException("Duplicate tilemap cell");
        }
    }

    public Optional<Bounds> bounds() {
        if (cells.isEmpty()) return Optional.empty();
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE;
        for (var cell : cells) {
            minX = Math.min(minX, cell.x());
            minY = Math.min(minY, cell.y());
            maxX = Math.max(maxX, cell.x());
            maxY = Math.max(maxY, cell.y());
        }
        return Optional.of(new Bounds(minX, minY, maxX, maxY));
    }
}
