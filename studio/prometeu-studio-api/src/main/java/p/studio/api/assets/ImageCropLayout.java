package p.studio.api.assets;

import java.util.BitSet;
import java.util.List;

/** Pixel occupancy shared by the import preview and the confirmed crop layout. */
public final class ImageCropLayout {
    public static final List<Integer> TILE_SIZES = List.of(8, 16, 32, 64, 128);

    public enum Problem {
        SIZE,
        OUTSIDE,
        OVERLAP,
        GRID
    }

    private final int width, height;
    private final BitSet occupied = new BitSet();

    public ImageCropLayout(int width, int height) {
        this.width = width;
        this.height = height;
        Math.multiplyExact(width, height);
    }

    public Problem check(int x, int y, int w, int h) {
        if (w <= 0 || h <= 0 || w % 8 != 0 || h % 8 != 0) return Problem.SIZE;
        if (x < 0 || y < 0 || x > width - w || y > height - h) return Problem.OUTSIDE;
        for (int row = y; row < y + h; row++) {
            int start = row * width + x;
            int hit = occupied.nextSetBit(start);
            if (hit >= 0 && hit < start + w) return Problem.OVERLAP;
        }
        return null;
    }

    public Problem add(ImageLibrary.Crop crop) {
        int x = crop.column(), y = crop.row(), w = crop.width(), h = crop.height();
        var problem = check(x, y, w, h);
        if (problem != null) return problem;
        for (int row = y; row < y + h; row++) {
            int start = row * width + x;
            occupied.set(start, start + w);
        }
        return null;
    }

    public static Problem checkGrid(
            int width, int height, int size, List<ImageLibrary.Crop> pixels) {
        return checkGrid(width, height, size, size, pixels);
    }

    public static Problem checkGrid(
            int width, int height, int cellWidth, int cellHeight, List<ImageLibrary.Crop> pixels) {
        if (cellWidth <= 0
                || cellHeight <= 0
                || cellWidth % 8 != 0
                || cellHeight % 8 != 0
                || width % cellWidth != 0
                || height % cellHeight != 0) return Problem.GRID;
        for (var crop : pixels)
            if (crop.width() != cellWidth
                    || crop.height() != cellHeight
                    || crop.column() % cellWidth != 0
                    || crop.row() % cellHeight != 0) return Problem.GRID;
        return null;
    }

    public static void validateImport(ImageLibrary.Source source) {
        var layout = new ImageCropLayout(source.width(), source.height());
        var pixels = source.crops().stream().map(c -> c.pixels(source.tileSize())).toList();
        for (var crop : pixels) {
            var problem = layout.add(crop);
            if (problem != null)
                throw new IllegalArgumentException("Invalid image crop: " + problem);
        }
        var recipe = source.recipe();
        if (recipe != null
                && recipe.mode().equals("grid")
                && checkGrid(
                                source.width(),
                                source.height(),
                                recipe.cellWidth(),
                                recipe.cellHeight(),
                                pixels)
                        != null) throw new IllegalArgumentException("Invalid spritesheet grid");
    }
}
