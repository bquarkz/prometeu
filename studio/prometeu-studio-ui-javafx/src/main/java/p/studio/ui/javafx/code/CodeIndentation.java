package p.studio.ui.javafx.code;

import static org.fxmisc.richtext.model.TwoDimensional.Bias.Forward;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import java.util.function.Supplier;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import org.fxmisc.richtext.CodeArea;
import org.slf4j.LoggerFactory;
import p.studio.api.project.ProjectLocalStudioSetup.EditorIndentationSetup;
import p.studio.language.api.IndentationLanguage;

final class CodeIndentation {
    private static final int MAX_INTERACTIVE_INDENT = 4096;
    private static final int MAX_INTERACTIVE_PREFIX = 4096;

    private CodeIndentation() {}

    static int prefixLength(String text, int limit) {
        int length = 0;
        while (length < limit) {
            char character = text.charAt(length);
            if (character != ' ' && character != '\t') {
                break;
            }
            length++;
        }
        return length;
    }

    static void onTab(
            CodeArea area, KeyEvent event, boolean composing, EditorIndentationSetup indentation) {
        if (event.isConsumed()
                || event.getCode() != KeyCode.TAB
                || !area.isEditable()
                || area.isDisabled()
                || composing
                || event.isControlDown()
                || event.isAltDown()
                || event.isMetaDown()) return;
        if (event.isShiftDown()) {
            unindent(area, event, indentation.width());
        } else {
            String unit = layoutPrefix(OptionalInt.of(1), indentation);
            if (unit == null) return;
            replace(
                    area,
                    event,
                    area.getSelection().getStart(),
                    area.getSelection().getEnd(),
                    unit);
        }
    }

    private record RemovedIndent(int offset, int length) {}

    private static void unindent(CodeArea area, KeyEvent event, int width) {
        int start = area.getSelection().getStart();
        int end = area.getSelection().getEnd();
        int first = area.offsetToPosition(start, Forward).getMajor();
        var lastPosition = area.offsetToPosition(end, Forward);
        int last = lastPosition.getMajor();
        if (end > start && lastPosition.getMinor() == 0) last--;
        var removed = new ArrayList<RemovedIndent>();
        var replacement = new StringBuilder();
        for (int line = first; line <= last; line++) {
            String text = area.getParagraph(line).getText();
            int count = 0;
            if (!text.isEmpty() && text.charAt(0) == '\t') count = 1;
            else
                while (count < text.length() && count < width && text.charAt(count) == ' ') count++;
            if (count > 0) removed.add(new RemovedIndent(area.getAbsolutePosition(line, 0), count));
            if (line > first) replacement.append('\n');
            replacement.append(text.substring(count));
        }
        if (!removed.isEmpty()) {
            int anchor = adjustedPosition(area.getAnchor(), removed);
            int caret = adjustedPosition(area.getCaretPosition(), removed);
            int blockStart = area.getAbsolutePosition(first, 0);
            int blockEnd = area.getAbsolutePosition(last, area.getParagraph(last).length());
            var undo = area.getUndoManager();
            undo.preventMerge();
            area.replaceText(blockStart, blockEnd, replacement.toString());
            area.selectRange(anchor, caret);
            undo.preventMerge();
            area.getCaretSelectionBind().clearTargetOffset();
            area.requestFollowCaret();
        }
        event.consume();
    }

    private static int adjustedPosition(int position, List<RemovedIndent> removed) {
        int result = position;
        for (var indent : removed)
            result -= Math.min(indent.length(), Math.max(0, position - indent.offset()));
        return result;
    }

    static void onEnter(
            CodeArea area,
            KeyEvent event,
            boolean composing,
            Supplier<OptionalInt> layout,
            EditorIndentationSetup indentationSetup) {
        if (event.isConsumed()
                || event.getCode() != KeyCode.ENTER
                || !area.isEditable()
                || area.isDisabled()
                || composing
                || event.isShiftDown()
                || event.isControlDown()
                || event.isAltDown()
                || event.isMetaDown()) {
            return;
        }

        int start = area.getSelection().getStart();
        var insertion = area.offsetToPosition(start, Forward);
        String text = area.getParagraph(insertion.getMajor()).getText();
        int indentation = prefixLength(text, insertion.getMinor());
        String prefix = layoutPrefix(resolve(layout), indentationSetup);
        replace(
                area,
                event,
                start,
                area.getSelection().getEnd(),
                "\n" + (prefix == null ? text.substring(0, indentation) : prefix));
    }

    static void onTyped(
            CodeArea area,
            KeyEvent event,
            boolean composing,
            IndentationLanguage.Snapshot layout,
            EditorIndentationSetup indentation) {
        if (event.isConsumed()
                || !area.isEditable()
                || area.isDisabled()
                || composing
                || event.isControlDown()
                || event.isMetaDown()
                || layout == null
                || area.getSelection().getLength() != 0
                || event.getCharacter().length() != 1) {
            return;
        }

        int caret = area.getCaretPosition();
        String prefix =
                layoutPrefix(
                        resolve(() -> layout.beforeClosing(caret, event.getCharacter())),
                        indentation);
        if (prefix == null) return;
        int column = area.getCaretColumn();
        if (column > MAX_INTERACTIVE_INDENT) return;
        String text = area.getParagraph(area.getCurrentParagraph()).getText();
        if (prefixLength(text, column) != column) return;
        replace(area, event, caret - column, caret, prefix + event.getCharacter());
    }

    static OptionalInt enterLevel(
            IndentationLanguage.Snapshot current,
            Checkpoint checkpoint,
            String line,
            int lineStart,
            int offset) {
        if (current != null) return resolve(() -> current.afterOpening(offset));
        int column = offset - lineStart;
        if (checkpoint == null
                || checkpoint.lineStart() != lineStart
                || column <= 0
                || column > line.length()
                || column > MAX_INTERACTIVE_PREFIX) {
            return OptionalInt.empty();
        }
        return resolve(
                () -> checkpoint.layout().afterEditingLine(lineStart, line.substring(0, column)));
    }

    record Checkpoint(IndentationLanguage.Snapshot layout, int lineStart) {}

    static Checkpoint advance(
            IndentationLanguage.Snapshot current,
            Checkpoint previous,
            int lineStart,
            String removed,
            String inserted) {
        if (hasLineBreak(removed) || hasLineBreak(inserted)) return null;
        if (current != null) return new Checkpoint(current, lineStart);
        return previous != null && previous.lineStart() == lineStart ? previous : null;
    }

    private static boolean hasLineBreak(String text) {
        return text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0;
    }

    static OptionalInt resolve(Supplier<OptionalInt> action) {
        try {
            return action.get();
        } catch (RuntimeException failure) {
            LoggerFactory.getLogger(CodeIndentation.class)
                    .warn("Failed to determine editor indentation", failure);
            return OptionalInt.empty();
        }
    }

    private static String layoutPrefix(OptionalInt level, EditorIndentationSetup indentation) {
        long count = (long) level.orElse(-1) * (indentation.usesTabs() ? 1 : indentation.width());
        return count >= 0 && count <= MAX_INTERACTIVE_INDENT
                ? (indentation.usesTabs() ? "\t" : " ").repeat((int) count)
                : null;
    }

    private static void replace(CodeArea area, KeyEvent event, int start, int end, String text) {
        var undo = area.getUndoManager();
        undo.preventMerge();
        area.replaceText(start, end, text);
        undo.preventMerge();
        area.getCaretSelectionBind().clearTargetOffset();
        area.requestFollowCaret();
        event.consume();
    }
}
