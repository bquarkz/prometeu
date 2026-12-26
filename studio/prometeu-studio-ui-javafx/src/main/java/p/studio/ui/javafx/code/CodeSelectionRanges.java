package p.studio.ui.javafx.code;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import p.studio.language.api.StructuralSelectionRange;

final class CodeSelectionRanges {
    private CodeSelectionRanges() {}

    record Selection(int anchor, int caret) {
        int start() {
            return Math.min(anchor, caret);
        }

        int end() {
            return Math.max(anchor, caret);
        }

        Selection expand(StructuralSelectionRange range) {
            return anchor > caret
                    ? new Selection(range.endUtf16(), range.startUtf16())
                    : new Selection(range.startUtf16(), range.endUtf16());
        }
    }

    static List<StructuralSelectionRange> chain(
            String text,
            Selection initial,
            List<StructuralSelectionRange> structural,
            boolean includeSubwords) {
        if (!CodeEditorTarget.characterBoundary(text, initial.anchor())
                || !CodeEditorTarget.characterBoundary(text, initial.caret())) return List.of();
        var candidates = new ArrayList<StructuralSelectionRange>();
        addWord(text, initial, includeSubwords, candidates);
        for (var range : structural) {
            if (initial.start() != initial.end() || initial.caret() != range.endUtf16()) {
                candidates.add(range);
            }
        }
        candidates.add(new StructuralSelectionRange(0, text.length()));
        candidates.removeIf(range ->
                !CodeEditorTarget.characterBoundary(text, range.startUtf16())
                        || !CodeEditorTarget.characterBoundary(text, range.endUtf16())
                        || range.startUtf16() > initial.start()
                        || range.endUtf16() < initial.end()
                        || range.startUtf16() >= range.endUtf16());
        candidates.sort(Comparator.comparingInt(range -> range.endUtf16() - range.startUtf16()));
        var chain = new ArrayList<StructuralSelectionRange>();
        int start = initial.start();
        int end = initial.end();
        for (var candidate : candidates) {
            if (candidate.startUtf16() <= start
                    && candidate.endUtf16() >= end
                    && (candidate.startUtf16() < start || candidate.endUtf16() > end)) {
                chain.add(candidate);
                start = candidate.startUtf16();
                end = candidate.endUtf16();
            }
        }
        return List.copyOf(chain);
    }

    private static void addWord(
            String text,
            Selection selection,
            boolean subwords,
            List<StructuralSelectionRange> candidates) {
        int point = selection.caret();
        boolean atWordEnd = point > 0 && wordCharacter(text.codePointBefore(point));
        if (point == text.length() || !wordCharacter(text.codePointAt(point))) {
            if (!atWordEnd) return;
            point -= Character.charCount(text.codePointBefore(point));
        }

        int start = point;
        int end = point;
        while (start > 0 && wordCharacter(text.codePointBefore(start))) {
            start -= Character.charCount(text.codePointBefore(start));
        }
        while (end < text.length() && wordCharacter(text.codePointAt(end))) {
            end += Character.charCount(text.codePointAt(end));
        }
        if (subwords && text.codePointAt(point) != '_') {
            int from = point;
            while (from > start && !subwordBoundary(text, from, end)) {
                from -= Character.charCount(text.codePointBefore(from));
            }
            int to = point + Character.charCount(text.codePointAt(point));
            while (to < end && !subwordBoundary(text, to, end)) {
                to += Character.charCount(text.codePointAt(to));
            }
            candidates.add(new StructuralSelectionRange(from, to));
        }
        candidates.add(new StructuralSelectionRange(start, end));
    }

    private static boolean subwordBoundary(String text, int offset, int end) {
        int before = text.codePointBefore(offset);
        int current = text.codePointAt(offset);
        if (before == '_' || current == '_') return true;
        if (combiningMark(current)) return false;
        int previous = offset;
        while (combiningMark(before)) {
            previous -= Character.charCount(before);
            if (previous == 0) break;
            before = text.codePointBefore(previous);
        }
        int next = offset + Character.charCount(current);
        return Character.isDigit(before) != Character.isDigit(current)
                || Character.isUpperCase(current)
                        && (Character.isLowerCase(before)
                                || Character.isUpperCase(before)
                                        && next < end
                                        && Character.isLowerCase(text.codePointAt(next)));
    }

    private static boolean wordCharacter(int point) {
        return Character.isLetterOrDigit(point) || point == '_' || combiningMark(point);
    }

    private static boolean combiningMark(int point) {
        return switch (Character.getType(point)) {
            case Character.NON_SPACING_MARK,
                    Character.COMBINING_SPACING_MARK,
                    Character.ENCLOSING_MARK ->
                    true;
            default -> false;
        };
    }
}
