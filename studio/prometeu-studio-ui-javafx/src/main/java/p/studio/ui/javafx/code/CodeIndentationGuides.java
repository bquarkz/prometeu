package p.studio.ui.javafx.code;

import javafx.scene.canvas.Canvas;
import javafx.scene.paint.Color;
import javafx.scene.paint.Paint;
import javafx.scene.shape.MoveTo;
import javafx.scene.text.Font;
import javafx.scene.text.Text;
import javafx.scene.text.TextFlow;
import org.fxmisc.richtext.CodeArea;

/** Presents indentation in the visible text viewport without changing paragraph layout. */
final class CodeIndentationGuides extends Canvas {
    private static final int EMPTY_LINE_CONTEXT = 16;
    private static final double GUIDE_WIDTH = .8;
    private static final double ROUNDING_TOLERANCE = .125;

    private int indentationWidth;
    private final Text space = new Text(" ");

    CodeIndentationGuides(int indentationWidth) {
        setIndentationWidth(indentationWidth);
        getStyleClass().add("code-editor-indent-guides");
        setManaged(false);
        setMouseTransparent(true);
    }

    void setIndentationWidth(int indentationWidth) {
        this.indentationWidth = indentationWidth > 0 ? indentationWidth : 4;
    }

    void paint(CodeArea area, Paint color) {
        var graphics = getGraphicsContext2D();
        graphics.clearRect(0, 0, getWidth(), getHeight());
        if (getWidth() <= 0
                || getHeight() <= 0
                || area.isWrapText()
                || color == null
                || Color.TRANSPARENT.equals(color)
                || area.getVisibleParagraphs().isEmpty()) {
            return;
        }
        graphics.setFill(color);

        int visible = area.getVisibleParagraphs().size();
        int first = area.visibleParToAllParIndex(0);
        int last = area.visibleParToAllParIndex(visible - 1);
        int from = Math.max(0, first - EMPTY_LINE_CONTEXT);
        int to = Math.min(area.getParagraphs().size(), last + 1 + EMPTY_LINE_CONTEXT);
        BlankRun blank = new BlankRun(0, 0);
        for (int row = 0; row < visible; row++) {
            int index = area.visibleParToAllParIndex(row);
            String text = area.getParagraph(index).getText();
            int prefix = prefixLength(text, text.length());
            if (prefix == 0 && !text.isEmpty()) {
                continue;
            }
            if (!(area.getParagraphGraphic(index) instanceof CodeGutter gutter)) {
                continue;
            }
            TextFlow flow = gutter.paragraphText();
            if (flow == null) {
                continue;
            }
            if (text.isEmpty() && index >= blank.end()) {
                blank = blankRun(area, index, from, to, Math.max(1, flow.getTabSize()));
            }
            if (prefix > 0 || blank.columns() > 0) {
                paintRow(gutter, flow, prefix, blank.columns());
            }
        }
    }

    private void paintRow(CodeGutter gutter, TextFlow text, int prefix, long blankColumns) {
        double advance = spaceAdvance(text);
        if (advance <= 0) {
            return;
        }

        var gutterTop = sceneToLocal(gutter.localToScene(gutter.getWidth(), 0));
        var gutterBottom = sceneToLocal(gutter.localToScene(0, gutter.getHeight()));
        double left = Math.max(0, gutterTop.getX());
        double top = Math.max(0, gutterTop.getY());
        double bottom = Math.min(getHeight(), gutterBottom.getY());
        if (bottom <= top || left >= getWidth()) {
            return;
        }

        double origin = caretX(text, 0, true);
        double end = prefix > 0 ? caretX(text, prefix - 1, false) : origin + advance * blankColumns;
        double pitch = advance * indentationWidth;
        double right = Math.min(getWidth(), end);
        double first = Math.max(1, Math.ceil((left - origin) / pitch));
        var graphics = getGraphicsContext2D();
        for (double x = origin + first * pitch; x <= right + ROUNDING_TOLERANCE; x += pitch) {
            double edge = Math.min(x, right);
            double start = Math.max(left, edge - GUIDE_WIDTH);
            if (edge > start) {
                graphics.fillRect(start, top, edge - start, bottom - top);
            }
        }
    }

    private double caretX(TextFlow text, int index, boolean leading) {
        var shape = text.caretShape(index, leading);
        if (shape.length == 0 || !(shape[0] instanceof MoveTo point)) {
            return Double.NaN;
        }
        var scene = text.localToScene(text.getInsets().getLeft() + point.getX(), 0);
        return sceneToLocal(scene).getX();
    }

    private double spaceAdvance(TextFlow flow) {
        for (var child : flow.getChildren()) {
            if (child instanceof Text text) {
                Font font = text.getFont();
                if (!font.equals(space.getFont())) {
                    space.setFont(font);
                }
                double width = space.getLayoutBounds().getWidth();
                var scene = flow.localToScene(width, 0);
                return sceneToLocal(scene).getX() - sceneToLocal(flow.localToScene(0, 0)).getX();
            }
        }
        return 0;
    }

    private static BlankRun blankRun(CodeArea area, int index, int from, int to, int tabSize) {
        int before = index - 1;
        while (before >= from && area.getParagraph(before).length() == 0) {
            before--;
        }
        int after = index + 1;
        while (after < to && area.getParagraph(after).length() == 0) {
            after++;
        }
        if (before < from || after >= to) {
            return new BlankRun(after, 0);
        }
        long beforeColumns = columns(area.getParagraph(before).getText(), tabSize);
        long afterColumns = columns(area.getParagraph(after).getText(), tabSize);
        return new BlankRun(after, Math.min(beforeColumns, afterColumns));
    }

    private static long columns(String text, int tabSize) {
        long columns = 0;
        int prefix = prefixLength(text, text.length());
        for (int index = 0; index < prefix; index++) {
            columns += text.charAt(index) == '\t' ? tabSize - columns % tabSize : 1;
        }
        return columns;
    }

    private static int prefixLength(String text, int limit) {
        int length = 0;
        while (length < limit) {
            char character = text.charAt(length);
            if (character != ' ' && character != '\t') break;
            length++;
        }
        return length;
    }
}
