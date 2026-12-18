package p.studio.ui.javafx.components;

import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.paint.Color;

/** Solid RGB over a separate opacity gauge, also drawable directly into a large palette grid. */
public final class PaletteSwatch extends Canvas {
    private static final Color SLASH = Color.web("#e43d47");
    private static final Color TRACK = Color.web("#50545b");
    private static final Color FILL = Color.web("#e5e8ed");
    private static final double GAP = 1, BAR_HEIGHT = 4;

    public PaletteSwatch(Color color, double size) {
        super(size, heightFor(size));
        setColor(color);
    }

    public void setColor(Color color) {
        draw(getGraphicsContext2D(), color, 0, 0, getWidth());
    }

    public static double heightFor(double size) {
        return size + GAP + BAR_HEIGHT;
    }

    public static void draw(GraphicsContext g, Color color, double x, double y, double size) {
        boolean transparent = color.getOpacity() == 0;
        g.setFill(
                transparent
                        ? Color.BLACK
                        : Color.color(color.getRed(), color.getGreen(), color.getBlue()));
        g.fillRect(x, y, size, size);
        g.setStroke(Color.GRAY);
        g.setLineWidth(1);
        g.strokeRect(x + .5, y + .5, size - 1, size - 1);
        if (transparent && size >= 4) {
            g.setStroke(SLASH);
            g.setLineWidth(Math.max(1.5, size / 9));
            g.strokeLine(x + 2, y + size - 2, x + size - 2, y + 2);
            g.setLineWidth(1);
        }
        double barY = y + size + GAP;
        g.setFill(TRACK);
        g.fillRect(x, barY, size, BAR_HEIGHT);
        g.setFill(FILL);
        g.fillRect(x, barY, size * color.getOpacity(), BAR_HEIGHT);
    }

    public static Color argb(int value) {
        return Color.rgb(
                (value >>> 16) & 255, (value >>> 8) & 255, value & 255, (value >>> 24) / 255.0);
    }
}
