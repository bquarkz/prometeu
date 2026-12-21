package p.studio.core.session;

import java.nio.file.Path;
import java.util.Map;

/** One worker observation; equality detects changes between review and confirmation. */
record ProjectResourceObservation(Map<Path, ProjectResourceEntry> entries) {
    ProjectResourceObservation {
        entries = Map.copyOf(entries);
    }
}
