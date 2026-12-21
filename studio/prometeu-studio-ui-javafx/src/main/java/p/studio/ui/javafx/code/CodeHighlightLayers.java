package p.studio.ui.javafx.code;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;
import p.studio.language.api.HighlightSpan;

/** Reconciles confirmed foregrounds with the lexical colors of the same text snapshot. */
final class CodeHighlightLayers {
    private CodeHighlightLayers() {}

    static List<CodeMarkup.Span> compose(
            String text,
            List<CodeMarkup.Span> lexical,
            List<HighlightSpan> confirmed,
            Function<String, String> styleForKind) {
        return composeResolved(lexical, resolve(text, confirmed, styleForKind));
    }

    static List<CodeMarkup.Span> resolve(
            String text, List<HighlightSpan> confirmed, Function<String, String> styleForKind) {
        var overlays = new ArrayList<CodeMarkup.Span>();
        for (var span : confirmed) {
            int start = span.startUtf16();
            int end = span.endUtf16();
            if (start < 0
                    || end <= start
                    || end > text.length()
                    || splitsPair(text, start)
                    || splitsPair(text, end)) continue;
            String style = styleForKind.apply(span.kind());
            if (style != null) overlays.add(new CodeMarkup.Span(start, end, style));
        }
        overlays.sort(Comparator.comparingInt(CodeMarkup.Span::start));
        int lastEnd = 0;
        for (var span : overlays) {
            if (span.start() < lastEnd) return List.of();
            lastEnd = span.end();
        }
        return List.copyOf(overlays);
    }

    static List<CodeMarkup.Span> composeResolved(
            List<CodeMarkup.Span> lexical, List<CodeMarkup.Span> overlays) {
        int lastEnd = 0;
        for (var span : overlays) {
            if (span.start() < lastEnd) return List.copyOf(lexical);
            lastEnd = span.end();
        }
        var result = new ArrayList<CodeMarkup.Span>();
        int first = 0;
        for (var base : lexical) {
            int cursor = base.start();
            while (first < overlays.size() && overlays.get(first).end() <= cursor) first++;
            for (int i = first; i < overlays.size(); i++) {
                var overlay = overlays.get(i);
                if (overlay.end() <= cursor) continue;
                if (overlay.start() >= base.end()) break;
                if (overlay.start() > cursor)
                    result.add(new CodeMarkup.Span(cursor, overlay.start(), base.style()));
                cursor = Math.min(base.end(), overlay.end());
                if (cursor == base.end()) break;
            }
            if (cursor < base.end())
                result.add(new CodeMarkup.Span(cursor, base.end(), base.style()));
        }
        result.addAll(overlays);
        result.sort(Comparator.comparingInt(CodeMarkup.Span::start));
        return List.copyOf(result);
    }

    private static boolean splitsPair(String text, int offset) {
        return offset > 0
                && offset < text.length()
                && Character.isHighSurrogate(text.charAt(offset - 1))
                && Character.isLowSurrogate(text.charAt(offset));
    }
}
