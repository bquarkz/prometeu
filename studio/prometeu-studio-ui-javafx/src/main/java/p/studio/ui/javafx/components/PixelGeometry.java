package p.studio.ui.javafx.components;

import javafx.scene.layout.Region;
import javafx.scene.shape.Polygon;

/**
 * Recomputes a vector outline at the actual layout size; corners do not stretch with panel width.
 */
final class PixelGeometry {
    private PixelGeometry() {}

    static void apply(Region region) {
        apply(region, false);
    }

    /** Tab edges meet the content surface; only the upper corners step inward. */
    static void applyTab(Region region) {
        apply(region, true);
    }

    private static void apply(Region region, boolean tab) {
        region.setScaleShape(false);
        region.setCenterShape(false);
        region.setPickOnBounds(true);
        Runnable update =
                () -> {
                    double w = region.getWidth(),
                            h = region.getHeight(),
                            s = Math.min(4, Math.min(w, h) / 6);
                    if (w <= 0 || h <= 0) return;
                    // Publish a new shape so the Region invalidates its cached outline/bounds after
                    // resize.
                    region.setShape(
                            tab
                                    ? new Polygon(
                                            2 * s, 0., w - 2 * s, 0., w - 2 * s, s, w - s, s, w - s,
                                            2 * s, w, 2 * s, w, h, 0., h, 0., 2 * s, s, 2 * s, s, s,
                                            2 * s, s)
                                    : new Polygon(
                                            2 * s, 0., w - 2 * s, 0., w - 2 * s, s, w - s, s, w - s,
                                            2 * s, w, 2 * s, w, h - 2 * s, w - s, h - 2 * s, w - s,
                                            h - s, w - 2 * s, h - s, w - 2 * s, h, 2 * s, h, 2 * s,
                                            h - s, s, h - s, s, h - 2 * s, 0., h - 2 * s, 0., 2 * s,
                                            s, 2 * s, s, s, 2 * s, s));
                };
        region.widthProperty().addListener((o, b, a) -> update.run());
        region.heightProperty().addListener((o, b, a) -> update.run());
        update.run();
    }
}
