package p.studio.api.automation;

import java.nio.file.Path;
import java.util.Map;

/** Neutral language query boundary. Values contain only JSON-compatible maps, lists and scalars. */
public interface LanguageQueries {
    Map<String, Object> query(
            Path projectRoot, String taskId, String operation, Map<String, Object> parameters);
}
