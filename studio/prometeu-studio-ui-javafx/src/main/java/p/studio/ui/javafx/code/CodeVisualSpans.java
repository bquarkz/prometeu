package p.studio.ui.javafx.code;

import static org.fxmisc.richtext.model.TwoDimensional.Bias.Backward;
import static org.fxmisc.richtext.model.TwoDimensional.Bias.Forward;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import org.fxmisc.richtext.CodeArea;
import org.fxmisc.richtext.model.StyleSpans;
import org.fxmisc.richtext.model.StyleSpansBuilder;
import org.fxmisc.richtext.model.TwoDimensional.Position;

/** Applies presentation-only UTF-16 ranges to the displayed editor text. */
final class CodeVisualSpans {
    private CodeVisualSpans() {}

    static void apply(CodeArea area, List<CodeMarkup.Span> highlights) {
        apply(area, highlights, List.of(), null, false);
    }

    static void apply(
            CodeArea area, List<CodeMarkup.Span> highlights, List<CodeMarkup.Span> diagnostics) {
        apply(area, highlights, diagnostics, null);
    }

    static void apply(
            CodeArea area,
            List<CodeMarkup.Span> highlights,
            List<CodeMarkup.Span> diagnostics,
            Runnable updateStylesheet) {
        apply(area, highlights, diagnostics, updateStylesheet, true);
    }

    private static void apply(
            CodeArea area,
            List<CodeMarkup.Span> highlights,
            List<CodeMarkup.Span> diagnostics,
            Runnable updateStylesheet,
            boolean replaceDiagnostics) {
        var updates = new ArrayList<StyleUpdate>();
        int length = area.getLength();
        if (length > 0) {
            var color = build(length, highlights);
            var desired =
                    diagnostics.isEmpty()
                            ? color
                            : color.overlay(
                                    build(length, diagnostics),
                                    (token, issue) ->
                                            token.isEmpty()
                                                    ? issue
                                                    : issue.isEmpty()
                                                            ? token
                                                            : List.of(
                                                                    token.iterator().next(),
                                                                    issue.iterator().next()));
            desired =
                    desired.overlay(
                            area.getStyleSpans(0, length),
                            (replacement, existing) ->
                                    mergeStyles(replacement, existing, replaceDiagnostics));
            var position = desired.offsetToPosition(0, Forward);
            Position changedStart = null;
            Position changedEnd = null;
            int offset = 0;
            int updateOffset = 0;
            for (int line = 0; line < area.getParagraphs().size(); line++) {
                int width = area.getParagraph(line).length();
                var end = position.offsetBy(width, Backward);
                boolean changed =
                        width > 0
                                && !desired.subView(position, end)
                                        .equals(area.getStyleSpans(line, 0, width));
                if (changed) {
                    if (changedStart == null) {
                        changedStart = position;
                        updateOffset = offset;
                    }
                    changedEnd = end;
                } else if (changedStart != null) {
                    updates.add(
                            new StyleUpdate(
                                    updateOffset, desired.subView(changedStart, changedEnd)));
                    changedStart = null;
                }
                if (line + 1 < area.getParagraphs().size()) {
                    position = end.offsetBy(1, Forward);
                    offset += width + 1;
                }
            }
            if (changedStart != null) {
                updates.add(
                        new StyleUpdate(updateOffset, desired.subView(changedStart, changedEnd)));
            }
        }
        if (updateStylesheet != null || !updates.isEmpty()) {
            preserveViewport(
                    area,
                    () -> {
                        if (updateStylesheet != null) {
                            updateStylesheet.run();
                        }
                        for (var update : updates) {
                            area.setStyleSpans(update.offset(), update.spans());
                        }
                    });
        }
    }

    static void clearLexicalSuffix(CodeArea area, int start) {
        int length = area.getLength();
        if (start <= 0 || start >= length) return;
        var builder = new StyleSpansBuilder<Collection<String>>();
        for (var span : area.getStyleSpans(start, length)) {
            var styles = new ArrayList<String>();
            for (var style : span.getStyle()) {
                if (!style.startsWith("code-token-")) styles.add(style);
            }
            builder.add(styles, span.getLength());
        }
        var replacement = builder.create();
        preserveViewport(area, () -> area.setStyleSpans(start, replacement));
    }

    static void restoreLexical(CodeArea area, List<CodeMarkup.Span> spans) {
        int length = area.getLength();
        if (length == 0) return;
        var desired =
                build(length, spans)
                        .overlay(
                                area.getStyleSpans(0, length),
                                (color, existing) -> {
                                    var styles = new ArrayList<String>();
                                    for (var style : existing) {
                                        if (!style.startsWith("code-token-")) styles.add(style);
                                    }
                                    styles.addAll(color);
                                    return styles;
                                });
        preserveViewport(area, () -> area.setStyleSpans(0, desired));
    }

    static void applyDocumentLinks(CodeArea area, List<CodeMarkup.Span> links) {
        int length = area.getLength();
        if (length == 0) return;
        var existing = area.getStyleSpans(0, length);
        var desired =
                existing.overlay(
                        build(length, links),
                        (styles, added) -> {
                            var combined = new ArrayList<>(styles);
                            combined.remove("code-document-link");
                            combined.addAll(added);
                            return combined;
                        });
        if (!desired.equals(existing)) preserveViewport(area, () -> area.setStyleSpans(0, desired));
    }

    static void applyDiagnostics(CodeArea area, List<CodeMarkup.Span> diagnostics) {
        int length = area.getLength();
        if (length == 0) return;
        var desired =
                area.getStyleSpans(0, length)
                        .overlay(
                                build(length, diagnostics),
                                (existing, added) -> {
                                    var styles = new ArrayList<String>();
                                    for (var style : existing)
                                        if (!style.startsWith("code-diagnostic-"))
                                            styles.add(style);
                                    styles.addAll(added);
                                    return styles;
                                });
        var updates = new ArrayList<StyleUpdate>();
        var position = desired.offsetToPosition(0, Forward);
        Position changedStart = null;
        Position changedEnd = null;
        int offset = 0;
        int updateOffset = 0;
        for (int line = 0; line < area.getParagraphs().size(); line++) {
            int width = area.getParagraph(line).length();
            var end = position.offsetBy(width, Backward);
            boolean changed =
                    width > 0
                            && !desired.subView(position, end)
                                    .equals(area.getStyleSpans(line, 0, width));
            if (changed) {
                if (changedStart == null) {
                    changedStart = position;
                    updateOffset = offset;
                }
                changedEnd = end;
            } else if (changedStart != null) {
                updates.add(
                        new StyleUpdate(updateOffset, desired.subView(changedStart, changedEnd)));
                changedStart = null;
            }
            if (line + 1 < area.getParagraphs().size()) {
                position = end.offsetBy(1, Forward);
                offset += width + 1;
            }
        }
        if (changedStart != null)
            updates.add(new StyleUpdate(updateOffset, desired.subView(changedStart, changedEnd)));
        if (!updates.isEmpty())
            preserveViewport(
                    area,
                    () -> {
                        for (var update : updates)
                            area.setStyleSpans(update.offset(), update.spans());
                    });
    }

    static void applyDiagnostics(
            CodeArea area, List<CodeMarkup.Span> diagnostics, List<CodeMarkup.Span> previous) {
        int length = area.getLength();
        var ranges = new ArrayList<CodeMarkup.Span>();
        ranges.addAll(previous);
        ranges.addAll(diagnostics);
        ranges.sort(Comparator.comparingInt(CodeMarkup.Span::start));
        int start = -1;
        int end = -1;
        for (var range : ranges) {
            int a = Math.max(0, Math.min(length, range.start()));
            int b = Math.max(0, Math.min(length, range.end()));
            if (a >= b) continue;
            if (start >= 0 && a > end) {
                applyDiagnosticRange(area, diagnostics, start, end);
                start = -1;
            }
            if (start < 0) {
                start = a;
                end = b;
            } else end = Math.max(end, b);
        }
        if (start >= 0) applyDiagnosticRange(area, diagnostics, start, end);
    }

    private static void applyDiagnosticRange(
            CodeArea area, List<CodeMarkup.Span> diagnostics, int start, int end) {
        var shifted = new ArrayList<CodeMarkup.Span>();
        for (var span : diagnostics) {
            int a = Math.max(start, span.start());
            int b = Math.min(end, span.end());
            if (a < b) shifted.add(new CodeMarkup.Span(a - start, b - start, span.style()));
        }
        var existing = area.getStyleSpans(start, end);
        var desired =
                existing.overlay(
                        build(end - start, shifted),
                        (old, added) -> {
                            var styles = new ArrayList<String>();
                            for (var style : old)
                                if (!style.startsWith("code-diagnostic-")) styles.add(style);
                            styles.addAll(added);
                            return styles;
                        });
        if (!desired.equals(existing))
            preserveViewport(area, () -> area.setStyleSpans(start, desired));
    }

    static Collection<String> mergeStyles(
            Collection<String> replacement,
            Collection<String> existing,
            boolean replaceDiagnostics) {
        var combined = new ArrayList<String>();
        for (var style : existing) {
            if (!style.startsWith("code-token-")
                    && !(replaceDiagnostics && style.startsWith("code-diagnostic-"))) {
                combined.add(style);
            }
        }
        combined.addAll(replacement);
        return combined;
    }

    private record StyleUpdate(int offset, StyleSpans<Collection<String>> spans) {}

    static void preserveViewport(CodeArea area, Runnable apply) {
        if (area.getScene() == null
                || area.getScene().getWindow() == null
                || !area.getScene().getWindow().isShowing()
                || area.getWidth() <= 0
                || area.getHeight() <= 0) {
            apply.run();
            return;
        }
        // Let RichTextFX handle its pending native caret request while the old cells still exist.
        area.layout();
        if (area.getVisibleParagraphs().isEmpty()) {
            apply.run();
            return;
        }
        int first = area.firstVisibleParToAllParIndex();
        double top = paragraphTop(area, first);
        double x = area.estimatedScrollXProperty().getValue();
        double y = area.estimatedScrollYProperty().getValue();
        apply.run();
        area.applyCss();
        area.layout();
        if (!area.getVisibleParagraphs().isEmpty()
                && area.firstVisibleParToAllParIndex() != first) {
            area.scrollYToPixel(y);
            if (area.firstVisibleParToAllParIndex() != first) {
                area.showParagraphAtTop(first);
            }
        }
        if (!area.getVisibleParagraphs().isEmpty()
                && area.firstVisibleParToAllParIndex() == first) {
            double movement = paragraphTop(area, first) - top;
            if (Math.abs(movement) >= 1) {
                area.scrollYBy(movement);
            }
        }
        if (area.estimatedScrollXProperty().getValue() != x) {
            area.scrollXToPixel(x);
        }
    }

    private static double paragraphTop(CodeArea area, int paragraph) {
        // The public paragraph bounds are clipped. The line number shares its paragraph's top.
        var number = area.getParagraphGraphic(paragraph);
        return number == null ? Double.NaN : area.sceneToLocal(number.localToScene(0, 0)).getY();
    }

    private static StyleSpans<Collection<String>> build(int length, List<CodeMarkup.Span> spans) {
        var builder = new StyleSpansBuilder<Collection<String>>();
        int offset = 0;
        for (var span : spans) {
            if (span.start() < offset || span.start() >= span.end() || span.end() > length) {
                continue;
            }
            if (offset < span.start()) {
                builder.add(List.of(), span.start() - offset);
            }
            builder.add(List.of(span.style()), span.end() - span.start());
            offset = span.end();
        }
        if (offset < length) {
            builder.add(List.of(), length - offset);
        }
        return builder.create();
    }
}
