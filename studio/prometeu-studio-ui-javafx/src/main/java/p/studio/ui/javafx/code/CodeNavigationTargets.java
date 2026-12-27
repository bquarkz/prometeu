package p.studio.ui.javafx.code;

import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.stream.IntStream;
import p.studio.api.session.Position;
import p.studio.api.session.ProjectHighlightSource;

/** Converts offsets using the immutable sources of one navigation query. */
final class CodeNavigationTargets {
    private final IdentityHashMap<ProjectHighlightSource, SourcePositions> positions =
            new IdentityHashMap<>();

    DefinitionTarget target(ProjectHighlightSource source, int from, int to, String label) {
        if (source.request().isEmpty() || source.sourceId().isEmpty() || to < from) return null;
        var index = positions.computeIfAbsent(source, item -> new SourcePositions(item.text()));
        var start = index.position(from);
        var end = index.position(to);
        if (start == null || end == null) return null;
        var id = source.sourceId().orElseThrow();
        return new DefinitionTarget(
                id,
                label.isEmpty() ? id : label + " · " + id,
                source.request().orElseThrow(),
                source.text(),
                start,
                end);
    }

    private record SourcePositions(String text, int[] lineStarts) {
        SourcePositions(String text) {
            this(text, lineStarts(text));
        }

        private static int[] lineStarts(String text) {
            int first = text.startsWith("\ufeff") ? 1 : 0;
            var starts = IntStream.builder().add(first);
            for (int i = first; i < text.length(); i++) {
                char character = text.charAt(i);
                if (character == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
                if (character == '\r' || character == '\n') starts.add(i + 1);
            }
            return starts.build().toArray();
        }

        Position position(int offset) {
            if (offset < lineStarts[0] || offset > text.length()) return null;
            if (offset > 0 && offset < text.length()) {
                char before = text.charAt(offset - 1);
                char after = text.charAt(offset);
                if (Character.isSurrogatePair(before, after) || before == '\r' && after == '\n')
                    return null;
            }
            int line = Arrays.binarySearch(lineStarts, offset);
            if (line < 0) line = -line - 2;
            return new Position(line, offset - lineStarts[line]);
        }
    }
}
