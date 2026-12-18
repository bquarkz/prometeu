package p.studio.api.execution;

import java.util.ArrayList;
import java.util.List;

public record ExecutionLogPage(
        List<ExecutionLogEntry> entries,
        long nextAfterSequence,
        long oldestSequence,
        long newestSequence,
        LogHealth health,
        long generation) {
    public ExecutionLogPage {
        entries = List.copyOf(entries);
    }

    public static ExecutionLogPage query(
            List<ExecutionLogEntry> entries,
            ExecutionLogQuery query,
            LogHealth health,
            long generation) {
        var matching = new ArrayList<ExecutionLogEntry>();
        long cursor = query.afterSequence();
        for (var entry : entries) {
            if (entry.sequence() <= cursor) continue;
            cursor = entry.sequence();
            if (query.matches(entry)) matching.add(entry);
            if (matching.size() == query.limit()) break;
        }
        return new ExecutionLogPage(
                matching,
                cursor,
                entries.isEmpty() ? 0 : entries.getFirst().sequence(),
                entries.isEmpty() ? 0 : entries.getLast().sequence(),
                health,
                generation);
    }
}
