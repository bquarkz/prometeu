package p.studio.ui.javafx.code;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import javafx.beans.value.ChangeListener;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.IndexRange;
import javafx.scene.control.Tooltip;
import org.fxmisc.richtext.model.TwoDimensional.Bias;
import p.studio.language.api.FoldingRegion;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.code.CodeFoldingRegions.Region;

final class CodeFolding {
    private static final String COLLAPSE_STYLE = "collapse";

    private final StudioEditorArea area;
    private final AppearanceContext appearance;
    private final Runnable changed;
    private final ChangeListener<Number> caretListener;
    private final ChangeListener<IndexRange> selectionListener;
    private List<Region> ranges = List.of();
    private final Set<Region> collapsed = new HashSet<>();
    private Set<String> remembered = Set.of();
    private Object sourceIdentity;
    private Object renderedRevision;
    private Set<Region> renderedCollapsed = Set.of();
    private BooleanSupplier current = () -> false;
    private boolean[] styled = new boolean[0];
    private boolean painting;

    CodeFolding(StudioEditorArea area, AppearanceContext appearance, Runnable changed) {
        this.area = area;
        this.appearance = appearance;
        this.changed = changed;
        caretListener =
                (observable, before, after) -> {
                    // RichTextFX can publish the caret before the selection anchor is updated.
                    if (!painting) reveal(after.intValue(), after.intValue());
                };
        selectionListener =
                (observable, before, after) -> {
                    if (!painting && after.getLength() > 0)
                        reveal(after.getStart(), after.getEnd());
                };
        area.caretPositionProperty().addListener(caretListener);
        area.selectionProperty().addListener(selectionListener);
        area.foldControl(this::control);
        area.foldReveal(this::reveal);
    }

    void source(Object identity) {
        if (Objects.equals(sourceIdentity, identity)) return;
        invalidate(false);
        sourceIdentity = identity;
    }

    void publish(List<FoldingRegion> regions, Object revision, BooleanSupplier current) {
        this.current = current;
        ranges = CodeFoldingRegions.project(area.getText(), regions);
        collapsed.clear();
        collapsed.addAll(CodeFoldingRegions.reconcile(ranges, remembered));
        if (Objects.equals(renderedRevision, revision)) {
            ranges.stream().filter(renderedCollapsed::contains).forEach(collapsed::add);
        }
        renderedRevision = revision;
        renderedCollapsed = Set.of();
        remembered = Set.of();
        pruneRevealed(area.getAnchor(), area.getCaretPosition());
        update();
    }

    void invalidate(boolean preserve) {
        if (preserve && !ranges.isEmpty()) {
            remembered = CodeFoldingRegions.identities(collapsed);
            renderedCollapsed = Set.copyOf(collapsed);
        }
        if (!preserve) {
            remembered = Set.of();
            edited();
        }
        current = () -> false;
        if (ranges.isEmpty()) return;
        ranges = List.of();
        collapsed.clear();
        // Inserted paragraphs may already have copied a collapsed style.
        styled = null;
        update();
    }

    void edited() {
        renderedRevision = null;
        renderedCollapsed = Set.of();
    }

    void close() {
        area.caretPositionProperty().removeListener(caretListener);
        area.selectionProperty().removeListener(selectionListener);
        area.foldControl(ignored -> null);
        area.foldReveal((anchor, caret) -> {});
        invalidate(false);
    }

    boolean available() {
        return current.getAsBoolean() && !ranges.isEmpty();
    }

    boolean hasCollapsed() {
        return current.getAsBoolean() && !collapsed.isEmpty();
    }

    void current(boolean collapse) {
        if (!available()) return;
        int line = area.getCurrentParagraph();
        ranges.stream()
                .filter(fold -> fold.contains(line) && collapse != collapsed.contains(fold))
                .min(Comparator.comparingInt(fold -> fold.last() - fold.first()))
                .ifPresent(fold -> set(fold, collapse));
    }

    void all(boolean collapse) {
        if (!available()) return;
        collapsed.clear();
        if (collapse) collapsed.addAll(ranges);
        moveSelectionOutOfFolds();
        update();
    }

    void reveal(int anchor, int caret) {
        if (!current.getAsBoolean()) {
            invalidate(true);
            return;
        }
        if (pruneRevealed(anchor, caret)) update();
    }

    private boolean pruneRevealed(int anchor, int caret) {
        if (collapsed.isEmpty()) return false;
        int first = area.offsetToPosition(Math.min(anchor, caret), Bias.Forward).getMajor();
        int last = area.offsetToPosition(Math.max(anchor, caret), Bias.Forward).getMajor();
        return collapsed.removeIf(
                fold -> fold.last() >= first && fold.first() < last || fold.hides(first));
    }

    private Node control(int paragraph) {
        if (!available()) return null;
        var found =
                ranges.stream()
                        .filter(fold -> fold.first() == paragraph)
                        .max(Comparator.comparingInt(Region::last));
        if (found.isEmpty()) return null;
        var fold = found.get();
        boolean closed = collapsed.contains(fold);
        var button = new Button();
        button.setId("code-fold-line-" + (paragraph + 1));
        button.getStyleClass().add("code-fold-button");
        button.setGraphic(
                (closed ? CodeIcon.DISCLOSURE : CodeIcon.DISCLOSURE_EXPANDED).glyph(appearance));
        var label =
                appearance.text(
                        closed ? "code.structure.unfold" : "code.structure.fold", paragraph + 1);
        button.setAccessibleText(label);
        button.setTooltip(new Tooltip(label));
        button.setFocusTraversable(false);
        button.setOnAction(event -> set(fold, !closed));
        return button;
    }

    private void set(Region fold, boolean collapse) {
        if (!available() || ranges.stream().noneMatch(candidate -> candidate == fold)) return;
        if (collapse) collapsed.add(fold);
        else collapsed.remove(fold);
        moveSelectionOutOfFolds();
        update();
    }

    private void moveSelectionOutOfFolds() {
        int caretLine = area.getCurrentParagraph();
        int anchorLine = area.offsetToPosition(area.getAnchor(), Bias.Forward).getMajor();
        int line = hidden(caretLine) ? caretLine : anchorLine;
        if (!hidden(line)) return;
        while (line > 0 && hidden(line)) line--;
        painting = true;
        try {
            area.moveTo(line, area.getParagraphLength(line));
        } finally {
            painting = false;
        }
    }

    private boolean hidden(int line) {
        return collapsed.stream().anyMatch(fold -> fold.hides(line));
    }

    private void update() {
        painting = true;
        try {
            apply();
        } finally {
            painting = false;
        }
        area.refreshFoldGraphics();
        changed.run();
    }

    private void apply() {
        int count = area.getParagraphs().size();
        int[] depth = new int[count + 1];
        for (var fold : collapsed) {
            depth[fold.first() + 1]++;
            depth[fold.last() + 1]--;
        }
        var next = new boolean[count];
        int active = 0;
        for (int line = 0; line < count; line++) {
            active += depth[line];
            next[line] = active > 0;
            if (styled != null && line < styled.length && styled[line] == next[line]) continue;
            var old = area.getParagraph(line).getParagraphStyle();
            if (old.contains(COLLAPSE_STYLE) == next[line]) continue;
            var style = new ArrayList<>(old);
            if (next[line]) style.add(COLLAPSE_STYLE);
            else style.remove(COLLAPSE_STYLE);
            area.setParagraphStyle(line, List.copyOf(style));
        }
        styled = next;
    }
}
