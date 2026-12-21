package p.studio.ui.javafx.code;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Tooltip;
import org.fxmisc.richtext.model.TwoDimensional.Bias;
import p.studio.api.session.ProjectLanguageService.SourceRange;
import p.studio.editor.StudioEditorArea;
import p.studio.ui.javafx.appearance.AppearanceContext;

final class CodeFolding {
    private static final String COLLAPSE_STYLE = "collapse";

    private record Fold(int first, int last) {
        boolean contains(int line) {
            return line >= first && line <= last;
        }

        boolean hides(int line) {
            return line > first && line <= last;
        }
    }

    private final StudioEditorArea area;
    private final AppearanceContext appearance;
    private List<Fold> ranges = List.of();
    private final Set<Fold> collapsed = new HashSet<>();
    private boolean[] styled = new boolean[0];

    CodeFolding(StudioEditorArea area, AppearanceContext appearance) {
        this.area = area;
        this.appearance = appearance;
        area.foldControl(this::control);
        area.foldReveal(this::reveal);
    }

    void publish(List<SourceRange> folds) {
        var next =
                folds.stream()
                        .map(range -> {
                            int last = range.end().line() - (range.end().character() == 0 ? 1 : 0);
                            return new Fold(range.start().line(), last);
                        })
                        .filter(fold ->
                                fold.last() > fold.first()
                                        && fold.last() < area.getParagraphs().size())
                        .distinct()
                        .toList();
        if (next.equals(ranges)) return;
        ranges = next;
        collapsed.retainAll(next);
        apply();
        area.refreshFoldGraphics();
    }

    void edited() {
        if (ranges.isEmpty() && collapsed.isEmpty()) return;
        ranges = List.of();
        if (!collapsed.isEmpty()) {
            collapsed.clear();
            // Inserted paragraphs can inherit the style of a collapsed paragraph.
            styled = null;
            apply();
        }
        area.refreshFoldGraphics();
    }

    boolean available() {
        return !ranges.isEmpty();
    }

    boolean hasCollapsed() {
        return !collapsed.isEmpty();
    }

    void current(boolean collapse) {
        int line = area.getCurrentParagraph();
        ranges.stream()
                .filter(fold -> fold.contains(line) && collapse != collapsed.contains(fold))
                .min(Comparator.comparingInt(fold -> fold.last() - fold.first()))
                .ifPresent(fold -> set(fold, collapse));
    }

    void all(boolean collapse) {
        collapsed.clear();
        if (collapse) collapsed.addAll(ranges);
        applyAndRevealCaret();
        area.refreshFoldGraphics();
    }

    void reveal(int anchor, int caret) {
        int first = area.offsetToPosition(Math.min(anchor, caret), Bias.Forward).getMajor();
        int last = area.offsetToPosition(Math.max(anchor, caret), Bias.Forward).getMajor();
        if (collapsed.removeIf(
                fold -> fold.last() >= first && fold.first() < last || fold.hides(first))) {
            apply();
            area.refreshFoldGraphics();
        }
    }

    private Node control(int paragraph) {
        var found =
                ranges.stream()
                        .filter(fold -> fold.first() == paragraph)
                        .max(Comparator.comparingInt(Fold::last));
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

    private void set(Fold fold, boolean collapse) {
        if (!ranges.contains(fold)) return;
        if (collapse) collapsed.add(fold);
        else collapsed.remove(fold);
        applyAndRevealCaret();
        area.refreshFoldGraphics();
    }

    private void applyAndRevealCaret() {
        apply();
        int caretLine = area.getCurrentParagraph();
        int anchorLine = area.offsetToPosition(area.getAnchor(), Bias.Forward).getMajor();
        if (styled[caretLine] || styled[anchorLine]) {
            int line = styled[caretLine] ? caretLine : anchorLine;
            while (line > 0 && styled[line]) line--;
            area.moveTo(line, area.getParagraphLength(line));
        }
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
