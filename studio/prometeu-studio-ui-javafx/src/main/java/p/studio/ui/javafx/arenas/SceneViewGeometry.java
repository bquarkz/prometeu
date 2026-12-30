package p.studio.ui.javafx.arenas;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Pixel-space geometry shared by the scene view's painting and hit testing. */
final class SceneViewGeometry {
    record Key(String scene, String object) {
        Key {
            Objects.requireNonNull(scene);
            Objects.requireNonNull(object);
        }
    }

    record Sprite(
            Key key,
            int x,
            int y,
            int width,
            int height,
            int[] pixels,
            int layer,
            int priority,
            long emissionOrder) {
        Sprite {
            Objects.requireNonNull(key);
            Objects.requireNonNull(pixels);
            if (width <= 0 || height <= 0 || (long) width * height != pixels.length)
                throw new IllegalArgumentException("Invalid sprite dimensions");
            pixels = pixels.clone();
        }

        @Override
        public int[] pixels() {
            return pixels.clone();
        }

        boolean visibleAt(long worldX, long worldY) {
            long localX = worldX - x;
            long localY = worldY - y;
            return localX >= 0
                    && localY >= 0
                    && localX < width
                    && localY < height
                    && (pixels[(int) localY * width + (int) localX] >>> 24) != 0;
        }
    }

    record TilePixels(int width, int height, int[] pixels) {
        TilePixels {
            Objects.requireNonNull(pixels);
            if (width <= 0 || height <= 0 || (long) width * height != pixels.length)
                throw new IllegalArgumentException("Invalid tile dimensions");
        }
    }

    record MapTile(String scene, UUID map, long x, long y, int layer, TilePixels image) {
        MapTile {
            Objects.requireNonNull(scene);
            Objects.requireNonNull(map);
            Objects.requireNonNull(image);
        }
    }

    record Bounds(long left, long top, long right, long bottom) {
        Bounds {
            if (right < left || bottom < top) throw new IllegalArgumentException("Invalid bounds");
        }

        boolean intersects(Sprite sprite) {
            return (long) sprite.x() < right
                    && (long) sprite.y() < bottom
                    && (long) sprite.x() + sprite.width() > left
                    && (long) sprite.y() + sprite.height() > top;
        }

        boolean contains(Sprite sprite) {
            return sprite.x() >= left
                    && sprite.y() >= top
                    && (long) sprite.x() + sprite.width() <= right
                    && (long) sprite.y() + sprite.height() <= bottom;
        }
    }

    static List<Sprite> ordered(List<Sprite> sprites) {
        return sprites.stream()
                .sorted(
                        Comparator.comparingInt(Sprite::layer)
                                .thenComparingInt(Sprite::priority)
                                .thenComparingLong(Sprite::emissionOrder))
                .toList();
    }

    static List<Sprite> at(List<Sprite> ordered, String activeScene, long x, long y) {
        var matches = new ArrayList<Sprite>();
        for (int i = ordered.size() - 1; i >= 0; i--) {
            var sprite = ordered.get(i);
            if (sprite.key().scene().equals(activeScene) && sprite.visibleAt(x, y))
                matches.add(sprite);
        }
        return List.copyOf(matches);
    }

    static List<Key> in(
            List<Sprite> ordered, String activeScene, Bounds bounds, boolean contained) {
        return ordered.stream()
                .filter(sprite -> sprite.key().scene().equals(activeScene))
                .filter(sprite -> contained ? bounds.contains(sprite) : bounds.intersects(sprite))
                .map(Sprite::key)
                .distinct()
                .toList();
    }

    private SceneViewGeometry() {}
}
