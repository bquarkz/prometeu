package p.studio.ui.javafx.window;

import java.util.*;
import javafx.geometry.Rectangle2D;
import p.studio.api.preferences.WindowGeometry;

/** Pure placement calculation; negative coordinates on an attached display are valid. */
final class WindowPlacement {
    private WindowPlacement() {}

    static WindowGeometry fit(
            WindowGeometry saved,
            List<Rectangle2D> screens,
            double minWidth,
            double minHeight,
            double defaultWidth,
            double defaultHeight) {
        Rectangle2D bounds = screens.getFirst();
        if (saved != null && Double.isFinite(saved.x()) && Double.isFinite(saved.y())) {
            double best = 0;
            for (var screen : screens) {
                double area =
                        Math.max(
                                        0,
                                        Math.min(
                                                        saved.x()
                                                                + positive(
                                                                        saved.width(),
                                                                        defaultWidth),
                                                        screen.getMaxX())
                                                - Math.max(saved.x(), screen.getMinX()))
                                * Math.max(
                                        0,
                                        Math.min(
                                                        saved.y()
                                                                + positive(
                                                                        saved.height(),
                                                                        defaultHeight),
                                                        screen.getMaxY())
                                                - Math.max(saved.y(), screen.getMinY()));
                if (area > best) {
                    best = area;
                    bounds = screen;
                }
            }
        }
        double width =
                Math.min(
                        bounds.getWidth(),
                        Math.max(
                                minWidth,
                                saved == null
                                        ? defaultWidth
                                        : positive(saved.width(), defaultWidth)));
        double height =
                Math.min(
                        bounds.getHeight(),
                        Math.max(
                                minHeight,
                                saved == null
                                        ? defaultHeight
                                        : positive(saved.height(), defaultHeight)));
        double x =
                saved == null || !Double.isFinite(saved.x())
                        ? bounds.getMinX() + (bounds.getWidth() - width) / 2
                        : saved.x();
        double y =
                saved == null || !Double.isFinite(saved.y())
                        ? bounds.getMinY() + (bounds.getHeight() - height) / 2
                        : saved.y();
        return new WindowGeometry(
                Math.max(bounds.getMinX(), Math.min(x, bounds.getMaxX() - width)),
                Math.max(bounds.getMinY(), Math.min(y, bounds.getMaxY() - height)),
                width,
                height,
                saved != null && saved.maximized());
    }

    private static double positive(double value, double fallback) {
        return Double.isFinite(value) && value > 0 ? value : fallback;
    }
}
