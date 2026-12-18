package p.studio.ui.javafx.play;

final class ViewportTransform {
    private ViewportTransform() {}

    static double fit(int width, int height, double availableWidth, double availableHeight) {
        if (width <= 0 || height <= 0 || availableWidth <= 0 || availableHeight <= 0) return 0;
        return Math.min(availableWidth / width, availableHeight / height);
    }

    static int coordinate(double local, double displayed, int nativeSize) {
        if (!Double.isFinite(local)
                || displayed <= 0
                || nativeSize <= 0
                || local < 0
                || local >= displayed) return -1;
        return (int) Math.floor(local / displayed * nativeSize);
    }
}
