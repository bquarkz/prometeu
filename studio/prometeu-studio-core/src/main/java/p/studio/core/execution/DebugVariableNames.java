package p.studio.core.execution;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import p.studio.api.execution.DebugInspection;
import p.studio.api.execution.ExecutionSources;

/** Projects names only when the captured source and paused frame identify one scope. */
final class DebugVariableNames {
    private record Symbol(String name, String type) {}

    static DebugInspection.Memory apply(
            DebugInspection.Memory page, ExecutionSources capture, DebugInspection.Frame frame) {
        Map<Integer, Symbol> names;
        if (page.domain().equals("globals")) {
            names = new HashMap<>();
            for (var entry : capture.globals().entrySet())
                names.put(
                        entry.getKey(),
                        new Symbol(
                                entry.getValue(),
                                capture.globalTypes().getOrDefault(entry.getKey(), "")));
        } else names = locals(capture, frame);
        var values = new ArrayList<DebugInspection.Value>(page.values().size());
        for (int i = 0; i < page.values().size(); i++) {
            var value = page.values().get(i);
            var symbol = names.get(page.start() + i);
            values.add(
                    new DebugInspection.Value(
                            value.type(),
                            value.value(),
                            value.truncated(),
                            symbol == null ? null : symbol.name(),
                            symbol != null
                                    && !value.truncated()
                                    && primitiveMatches(symbol.type(), value.type())));
        }
        return new DebugInspection.Memory(
                page.domain(), page.frame(), page.start(), page.requested(), page.limit(), values);
    }

    private static boolean primitiveMatches(String declared, String actual) {
        return switch (declared) {
            case "int" -> actual.equals("int32");
            case "long" -> actual.equals("int64");
            case "float" -> actual.equals("float64");
            case "bool" -> actual.equals("boolean");
            default -> false;
        };
    }

    private static Map<Integer, Symbol> locals(
            ExecutionSources capture, DebugInspection.Frame frame) {
        if (frame == null || frame.span() == null) return Map.of();
        var span = frame.span();
        var functions =
                capture.variables().stream()
                        .filter(f ->
                                f.fileId() == span.fileId()
                                        && f.start() <= span.start()
                                        && span.start() < f.end())
                        .toList();
        if (functions.size() != 1) return Map.of();
        var current = new HashMap<String, ExecutionSources.Variable>();
        var ambiguous = new HashSet<String>();
        for (var v : functions.getFirst().values())
            if (v.start() <= span.start() && span.start() < v.end()) {
                var old = current.get(v.name());
                if (old == null || v.start() > old.start()) {
                    current.put(v.name(), v);
                    ambiguous.remove(v.name());
                } else if (v.start() == old.start() && !v.equals(old)) ambiguous.add(v.name());
            }
        var result = new HashMap<Integer, Symbol>();
        for (var v : current.values())
            if (!ambiguous.contains(v.name()))
                for (int i = 0; i < v.width(); i++) {
                    int slot = v.slot() + i;
                    if (slot < 0 || slot >= frame.slots() || result.containsKey(slot))
                        return Map.of();
                    result.put(
                            slot,
                            new Symbol(
                                    v.width() == 1 ? v.name() : v.name() + "[" + i + "]",
                                    v.width() == 1 ? v.type() : ""));
                }
        return result;
    }
}
