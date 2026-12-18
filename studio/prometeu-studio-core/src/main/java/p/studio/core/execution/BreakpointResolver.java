package p.studio.core.execution;

import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import p.studio.api.execution.ExecutionSources;

/** Resolves an editor intent against source text captured by one compilation. */
final class BreakpointResolver {
    enum Status {
        RESOLVED,
        SOURCE_CHANGED,
        NO_SYMBOLS,
        NO_CODE,
        AMBIGUOUS,
        INVALID_SYMBOLS
    }

    record Mapping(int pc, int fileId, int start, int end) {}

    record Result(Status status, int pc) {
        static Result pending(Status status) {
            return new Result(status, -1);
        }
    }

    private record Span(int start, int end) {}

    static Result resolve(
            ExecutionSources.Source source,
            String editorRevision,
            int line,
            List<Mapping> mappings) {
        if (line < 1) throw new IllegalArgumentException("Line must be positive");
        if (!source.sha256().equals(editorRevision)) return Result.pending(Status.SOURCE_CHANGED);
        if (mappings == null) return Result.pending(Status.NO_SYMBOLS);
        byte[] bytes = source.text().getBytes(StandardCharsets.UTF_8);
        int lineStart = 0;
        for (int current = 1; current < line; current++) {
            while (lineStart < bytes.length && bytes[lineStart] != '\n' && bytes[lineStart] != '\r')
                lineStart++;
            if (lineStart == bytes.length) return Result.pending(Status.NO_CODE);
            if (bytes[lineStart] == '\r'
                    && lineStart + 1 < bytes.length
                    && bytes[lineStart + 1] == '\n') lineStart++;
            lineStart++;
        }
        int lineEnd = lineStart;
        while (lineEnd < bytes.length && bytes[lineEnd] != '\n' && bytes[lineEnd] != '\r')
            lineEnd++;
        Map<Span, Integer> candidates = new HashMap<>();
        for (Mapping mapping : mappings) {
            if (mapping.fileId() != source.fileId()) continue;
            if (mapping.pc() < 0
                    || mapping.start() < 0
                    || mapping.end() < mapping.start()
                    || mapping.end() > bytes.length) return Result.pending(Status.INVALID_SYMBOLS);
            if (!boundary(bytes, mapping.start()) || !boundary(bytes, mapping.end())) {
                return Result.pending(Status.INVALID_SYMBOLS);
            }
            if (mapping.start() >= lineStart && mapping.start() < lineEnd)
                candidates.merge(new Span(mapping.start(), mapping.end()), mapping.pc(), Math::min);
        }
        if (candidates.isEmpty()) return Result.pending(Status.NO_CODE);
        // A statement and its nested expressions can each have source spans on the
        // same line. They describe one statement when one span encloses all others.
        // Distinct or overlapping statements remain ambiguous.
        boolean oneStatement =
                candidates.keySet().stream()
                        .anyMatch(outer ->
                                candidates.keySet().stream()
                                        .allMatch(inner ->
                                                outer.start() <= inner.start()
                                                        && outer.end() >= inner.end()));
        if (!oneStatement) return Result.pending(Status.AMBIGUOUS);
        var ordered = mappings.stream().sorted(Comparator.comparingInt(Mapping::pc)).toList();
        boolean inRun = false;
        int runs = 0;
        for (Mapping mapping : ordered) {
            boolean same =
                    mapping.fileId() == source.fileId()
                            && candidates.containsKey(new Span(mapping.start(), mapping.end()));
            if (same && !inRun) runs++;
            inRun = same;
        }
        if (runs > 1) return Result.pending(Status.AMBIGUOUS);
        int pc = candidates.values().stream().mapToInt(Integer::intValue).min().orElseThrow();
        for (Mapping mapping : mappings) {
            if (mapping.pc() == pc
                    && (mapping.fileId() != source.fileId()
                            || !candidates.containsKey(new Span(mapping.start(), mapping.end()))))
                return Result.pending(Status.AMBIGUOUS);
        }
        return new Result(Status.RESOLVED, pc);
    }

    private static boolean boundary(byte[] bytes, int offset) {
        return offset == bytes.length || (bytes[offset] & 0xc0) != 0x80;
    }
}
