package p.studio.ui.javafx.code;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import javafx.geometry.Bounds;
import javafx.geometry.Rectangle2D;

/** Keeps the signature on screen and away from completion below the caret when possible. */
final class CodeSignaturePopupPlacement {
    private CodeSignaturePopupPlacement() {}

    private enum Side {
        ABOVE,
        BELOW,
        RIGHT,
        LEFT
    }

    /**
     * Fits the requested outer popup size to the screen and avoids the completion popup, if any.
     * The returned rectangle can be smaller than requested when the available space is limited.
     */
    static Optional<Rectangle2D> fit(
            Bounds caret,
            Rectangle2D screen,
            Rectangle2D completion,
            double preferredWidth,
            double preferredHeight) {
        Rectangle2D best = null;
        double largestArea = 0;
        for (var side : Side.values()) {
            var zone = zone(caret, screen, side);
            for (var space : freeAreas(zone, completion)) {
                var placed = place(caret, side, space, preferredWidth, preferredHeight);
                if (placed.getWidth() == preferredWidth && placed.getHeight() == preferredHeight)
                    return Optional.of(placed);
                double area = placed.getWidth() * placed.getHeight();
                if (area > largestArea) {
                    largestArea = area;
                    best = placed;
                }
            }
        }
        if (best == null) {
            for (var space : freeAreas(screen, completion)) {
                var placed = place(caret, Side.BELOW, space, preferredWidth, preferredHeight);
                double area = placed.getWidth() * placed.getHeight();
                if (area > largestArea) {
                    largestArea = area;
                    best = placed;
                }
            }
        }
        return Optional.ofNullable(best);
    }

    private static Rectangle2D zone(Bounds caret, Rectangle2D screen, Side side) {
        double left = screen.getMinX();
        double top = screen.getMinY();
        double right = screen.getMaxX();
        double bottom = screen.getMaxY();
        return switch (side) {
            case ABOVE -> rectangle(left, top, right, clamp(caret.getMinY() - 2, top, bottom));
            case BELOW -> rectangle(left, clamp(caret.getMaxY() + 2, top, bottom), right, bottom);
            case RIGHT -> rectangle(clamp(caret.getMaxX() + 16, left, right), top, right, bottom);
            case LEFT -> rectangle(left, top, clamp(caret.getMinX() - 16, left, right), bottom);
        };
    }

    private static List<Rectangle2D> freeAreas(Rectangle2D zone, Rectangle2D completion) {
        if (zone.getWidth() <= 0 || zone.getHeight() <= 0) return List.of();
        if (completion == null || !zone.intersects(completion)) return List.of(zone);

        // Any rectangle that avoids completion fits in at least one of these four strips.
        var spaces = new ArrayList<Rectangle2D>(4);
        double left = zone.getMinX();
        double right = zone.getMaxX();
        double top = zone.getMinY();
        double bottom = zone.getMaxY();
        addArea(spaces, left, top, right, Math.min(bottom, completion.getMinY()));
        addArea(spaces, left, Math.max(top, completion.getMaxY()), right, bottom);
        addArea(spaces, Math.max(left, completion.getMaxX()), top, right, bottom);
        addArea(spaces, left, top, Math.min(right, completion.getMinX()), bottom);
        return spaces;
    }

    private static void addArea(
            List<Rectangle2D> spaces, double left, double top, double right, double bottom) {
        if (right > left && bottom > top) spaces.add(rectangle(left, top, right, bottom));
    }

    private static Rectangle2D place(
            Bounds caret,
            Side side,
            Rectangle2D space,
            double preferredWidth,
            double preferredHeight) {
        double width = Math.min(preferredWidth, space.getWidth());
        double height = Math.min(preferredHeight, space.getHeight());
        double x =
                switch (side) {
                    case ABOVE, BELOW -> caret.getMinX();
                    case RIGHT -> caret.getMaxX() + 16;
                    case LEFT -> caret.getMinX() - width - 16;
                };
        double y = side == Side.ABOVE ? caret.getMinY() - height - 2 : caret.getMaxY() + 2;
        return new Rectangle2D(
                clamp(x, space.getMinX(), space.getMaxX() - width),
                clamp(y, space.getMinY(), space.getMaxY() - height),
                width,
                height);
    }

    private static Rectangle2D rectangle(double left, double top, double right, double bottom) {
        return new Rectangle2D(left, top, right - left, bottom - top);
    }

    private static double clamp(double value, double minimum, double maximum) {
        return Math.max(minimum, Math.min(value, maximum));
    }
}
