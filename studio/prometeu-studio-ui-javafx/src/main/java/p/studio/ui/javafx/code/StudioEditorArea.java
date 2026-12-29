package p.studio.ui.javafx.code;

import java.util.List;
import java.util.function.IntFunction;
import javafx.beans.InvalidationListener;
import javafx.beans.value.ChangeListener;
import javafx.css.CssMetaData;
import javafx.css.SimpleStyleableObjectProperty;
import javafx.css.Styleable;
import javafx.css.StyleableObjectProperty;
import javafx.css.StyleablePropertyFactory;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.paint.Color;
import javafx.scene.paint.Paint;
import javafx.scene.text.TextFlow;
import org.fxmisc.richtext.CodeArea;
import org.fxmisc.richtext.LineNumberFactory;

public final class StudioEditorArea extends CodeArea {
    private static final javafx.css.PseudoClass EXECUTION_LINE =
            javafx.css.PseudoClass.getPseudoClass("debug-execution");
    private static final javafx.css.PseudoClass CURRENT_LINE =
            javafx.css.PseudoClass.getPseudoClass("code-current-line");
    private static final StyleablePropertyFactory<StudioEditorArea> STYLES =
            new StyleablePropertyFactory<>(CodeArea.getClassCssMetaData());
    private static final CssMetaData<StudioEditorArea, Paint> GUIDE_PAINT =
            STYLES.createPaintCssMetaData(
                    "-studio-indent-guide-color", area -> area.guidePaint, Color.TRANSPARENT);

    private final StyleableObjectProperty<Paint> guidePaint =
            new SimpleStyleableObjectProperty<>(GUIDE_PAINT, this, "guidePaint", Color.TRANSPARENT);
    private final CodeIndentationGuides guides;
    private final IntFunction<Node> lineNumbers = LineNumberFactory.get(this);
    private java.util.function.BiConsumer<Integer, Integer> foldReveal = (a, c) -> {};
    private IntFunction<Node> foldControl = ignored -> null;
    private IntFunction<Node> breakpointControl = ignored -> null;
    private boolean guidesDirty = true;
    private final InvalidationListener invalidateGuides = observable -> guidesDirty = true;
    private final ChangeListener<Double> scrollGuides =
            (observable, previous, current) -> guidesDirty = true;
    private final Runnable paintGuides = this::paintGuides;
    private final ChangeListener<Scene> moveGuides =
            (observable, previous, current) -> {
                if (previous != null) {
                    previous.removePostLayoutPulseListener(paintGuides);
                }
                if (current != null) {
                    guidesDirty = true;
                    current.addPostLayoutPulseListener(paintGuides);
                }
            };

    public StudioEditorArea(int indentationWidth) {
        setParagraphGraphicFactory(index ->
                new CodeGutter(
                        lineNumbers.apply(index),
                        foldControl.apply(index),
                        breakpointControl.apply(index)));
        guides = new CodeIndentationGuides(indentationWidth);
        getChildren().add(guides);
        sceneProperty().addListener(moveGuides);
        estimatedScrollXProperty().addListener(scrollGuides);
        estimatedScrollYProperty().addListener(scrollGuides);
        getVisibleParagraphs().addListener(invalidateGuides);
        guidePaint.addListener(invalidateGuides);
    }

    public void foldControl(IntFunction<Node> control) {
        foldControl = control;
    }

    public void breakpointControl(IntFunction<Node> control) {
        breakpointControl = control;
    }

    public void refreshBreakpointGraphics() {
        for (int row = 0; row < getVisibleParagraphs().size(); row++) {
            int index = visibleParToAllParIndex(row);
            if (getParagraphGraphic(index) instanceof CodeGutter gutter)
                gutter.setBreakpoint(breakpointControl.apply(index));
        }
    }

    public void foldReveal(java.util.function.BiConsumer<Integer, Integer> reveal) {
        foldReveal = reveal;
    }

    public void revealFold(int anchor, int caret) {
        foldReveal.accept(anchor, caret);
    }

    public void refreshFoldGraphics() {
        int visible = getVisibleParagraphs().size();
        for (int row = 0; row < visible; row++) {
            int index = visibleParToAllParIndex(row);
            if (getParagraphGraphic(index) instanceof CodeGutter gutter) {
                gutter.setFold(foldControl.apply(index));
            }
        }
    }

    public void configureIndentationWidth(int width) {
        guides.setIndentationWidth(width);
        guidesDirty = true;
    }

    @Override
    public List<CssMetaData<? extends Styleable, ?>> getCssMetaData() {
        return STYLES.getCssMetaData();
    }

    @Override
    protected void layoutChildren() {
        super.layoutChildren();
        var insets = getInsets();
        guides.relocate(insets.getLeft(), insets.getTop());
        guides.setWidth(Math.max(0, getWidth() - insets.getLeft() - insets.getRight()));
        guides.setHeight(Math.max(0, getHeight() - insets.getTop() - insets.getBottom()));
        guidesDirty = true;
    }

    private void paintGuides() {
        updateExecutionHighlights();
        if (!guidesDirty) {
            return;
        }
        for (Node node = this; node != null; node = node.getParent()) {
            if (!node.isVisible()) {
                return;
            }
        }
        guidesDirty = false;
        repairParagraphWidths();
        guides.paint(this, guidePaint.get());
    }

    private void updateExecutionHighlights() {
        for (int row = 0; row < getVisibleParagraphs().size(); row++) {
            int index = visibleParToAllParIndex(row);
            if (getParagraphGraphic(index) instanceof CodeGutter gutter
                    && gutter.getParent() != null) {
                gutter.getParent()
                        .pseudoClassStateChanged(
                                EXECUTION_LINE,
                                getParagraph(index)
                                        .getParagraphStyle()
                                        .contains("debug-execution-line"));
                gutter.getParent()
                        .pseudoClassStateChanged(
                                CURRENT_LINE, isFocused() && index == getCurrentParagraph());
            }
        }
    }

    private void repairParagraphWidths() {
        if (isWrapText()) return;
        int visible = getVisibleParagraphs().size();
        for (int row = 0; row < visible; row++) {
            int index = visibleParToAllParIndex(row);
            if (!(getParagraphGraphic(index) instanceof CodeGutter gutter)) continue;
            TextFlow flow = gutter.paragraphText();
            if (flow == null || !flow.isVisible()) continue;
            double preferred = flow.prefWidth(-1);
            if (Double.isFinite(preferred) && preferred > flow.getWidth() + 1) {
                // A paragraph measured before its tab was laid out can retain a narrow
                // TextFlow even though wrapping is disabled. Its cell still has the
                // height of one line, so the wrapped glyphs overlap following lines.
                flow.resize(preferred, flow.prefHeight(preferred));
                flow.getParent().requestLayout();
            }
        }
    }

    @Override
    public void dispose() {
        sceneProperty().removeListener(moveGuides);
        var scene = getScene();
        if (scene != null) {
            scene.removePostLayoutPulseListener(paintGuides);
        }
        estimatedScrollXProperty().removeListener(scrollGuides);
        estimatedScrollYProperty().removeListener(scrollGuides);
        getVisibleParagraphs().removeListener(invalidateGuides);
        guidePaint.removeListener(invalidateGuides);
        super.dispose();
    }
}
