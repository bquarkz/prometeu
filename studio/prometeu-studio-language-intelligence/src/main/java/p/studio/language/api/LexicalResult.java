package p.studio.language.api;

import java.util.List;
import java.util.Objects;

/** A complete classification and the proven relationship to its incremental base, if any. */
public record LexicalResult(
        String base,
        String text,
        int start,
        int end,
        int baseConvergence,
        int convergence,
        List<LexicalSegment> segments) {
    public LexicalResult {
        Objects.requireNonNull(text);
        segments = List.copyOf(segments);
        if (start < 0 || end < start || end > text.length())
            throw new IllegalArgumentException("Invalid recalculated range");
        if (base == null) {
            if (start != 0 || end != text.length() || baseConvergence != -1 || convergence != -1)
                throw new IllegalArgumentException("Full result must cover the document");
        } else {
            if (start > base.length() || !base.regionMatches(0, text, 0, start))
                throw new IllegalArgumentException("Invalid preserved prefix");
            if (baseConvergence == -1 || convergence == -1) {
                if (baseConvergence != -1 || convergence != -1 || end != text.length())
                    throw new IllegalArgumentException("Invalid absent convergence");
            } else if (baseConvergence < start
                    || baseConvergence > base.length()
                    || convergence != end
                    || convergence > text.length()
                    || !base.substring(baseConvergence).equals(text.substring(convergence))) {
                throw new IllegalArgumentException("Invalid converged suffix");
            }
        }
        int cursor = 0;
        for (var segment : segments) {
            if (segment.start() < cursor
                    || segment.end() <= segment.start()
                    || segment.end() > text.length())
                throw new IllegalArgumentException("Invalid segment coverage");
            cursor = segment.end();
        }
    }

    public static LexicalResult full(String text, List<LexicalSegment> segments) {
        return new LexicalResult(null, text, 0, text.length(), -1, -1, segments);
    }
}
