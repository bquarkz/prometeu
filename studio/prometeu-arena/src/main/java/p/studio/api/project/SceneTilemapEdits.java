package p.studio.api.project;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Pure editing operations for one Scene-owned tilemap. */
public final class SceneTilemapEdits {
    private SceneTilemapEdits() {}

    public record Position(int x, int y) {}

    /** Consecutive cells intersected by a gesture, including both endpoints. */
    public static List<Position> line(Position from, Position to, int maxCells) {
        if (maxCells < 1) throw new IllegalArgumentException("Expected a positive stroke budget");
        long x = from.x(), y = from.y();
        long dx = Math.abs((long) to.x() - x), dy = Math.abs((long) to.y() - y);
        if (Math.max(dx, dy) + 1 > maxCells)
            throw new IllegalArgumentException("Stroke exceeds operation budget");
        long sx = x < to.x() ? 1 : -1, sy = y < to.y() ? 1 : -1;
        long error = dx - dy;
        var result = new ArrayList<Position>();
        while (true) {
            result.add(new Position((int) x, (int) y));
            if (x == to.x() && y == to.y()) return List.copyOf(result);
            long twice = 2 * error;
            if (twice > -dy) {
                error -= dy;
                x += sx;
            }
            if (twice < dx) {
                error += dx;
                y += sy;
            }
        }
    }

    /** Region under the bucket; the caller sets a safe preview/operation budget. */
    public static Set<Position> fillRegion(SceneTilemap map, Position start, int maxCells) {
        if (maxCells < 1) throw new IllegalArgumentException("Expected a positive fill budget");
        var bounds = map.bounds().orElse(null);
        if (bounds == null
                || start.x() < bounds.minX()
                || start.x() > bounds.maxX()
                || start.y() < bounds.minY()
                || start.y() > bounds.maxY()) return Set.of();
        Map<Position, SceneTilemap.Cell> cells = new HashMap<>();
        for (var cell : map.cells()) cells.put(new Position(cell.x(), cell.y()), cell);
        var expected = cells.get(start);
        var result = new HashSet<Position>();
        var pending = new ArrayDeque<Position>();
        pending.add(start);
        while (!pending.isEmpty()) {
            var pos = pending.removeFirst();
            if (result.contains(pos) || !same(expected, cells.get(pos))) continue;
            if (result.size() == maxCells)
                throw new IllegalArgumentException("Fill exceeds operation budget");
            result.add(pos);
            if (pos.x() > bounds.minX()) pending.add(new Position(pos.x() - 1, pos.y()));
            if (pos.x() < bounds.maxX()) pending.add(new Position(pos.x() + 1, pos.y()));
            if (pos.y() > bounds.minY()) pending.add(new Position(pos.x(), pos.y() - 1));
            if (pos.y() < bounds.maxY()) pending.add(new Position(pos.x(), pos.y() + 1));
        }
        return Set.copyOf(result);
    }

    /** Replace or erase the supplied positions as one immutable edit. */
    public static SceneTilemap apply(
            SceneTilemap map,
            Set<Position> positions,
            String tile,
            String palette,
            boolean flipX,
            boolean flipY) {
        if ((tile == null) != (palette == null))
            throw new IllegalArgumentException("Tile and palette must both be present or absent");
        Map<Position, SceneTilemap.Cell> cells = new HashMap<>();
        for (var cell : map.cells()) cells.put(new Position(cell.x(), cell.y()), cell);
        for (var position : positions) {
            if (tile == null) cells.remove(position);
            else
                cells.put(
                        position,
                        new SceneTilemap.Cell(
                                position.x(), position.y(), tile, palette, flipX, flipY));
        }
        var ordered =
                cells.values().stream()
                        .sorted(
                                Comparator.comparingInt(SceneTilemap.Cell::y)
                                        .thenComparingInt(SceneTilemap.Cell::x))
                        .toList();
        return new SceneTilemap(
                map.id(),
                map.name(),
                map.glyphBank(),
                map.tileSize(),
                map.layer(),
                map.x(),
                map.y(),
                map.parallaxX(),
                map.parallaxY(),
                ordered);
    }

    private static boolean same(SceneTilemap.Cell a, SceneTilemap.Cell b) {
        if (a == null || b == null) return a == b;
        return a.tile().equals(b.tile())
                && a.palette().equals(b.palette())
                && a.flipX() == b.flipX()
                && a.flipY() == b.flipY();
    }
}
