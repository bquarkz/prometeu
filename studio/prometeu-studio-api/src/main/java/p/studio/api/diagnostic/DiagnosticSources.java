package p.studio.api.diagnostic;

import java.nio.file.Path;
import java.util.Map;

/** Project-bound read-only source admission and revision checking, implemented outside UI. */
@FunctionalInterface
public interface DiagnosticSources {
    record Source(String status, Path path, String text, int start, int end) {}

    Source read(Map<String, Object> origin);

    static DiagnosticSources unavailable() {
        return origin -> new Source("Source navigation unavailable", null, "", 0, 0);
    }
}
