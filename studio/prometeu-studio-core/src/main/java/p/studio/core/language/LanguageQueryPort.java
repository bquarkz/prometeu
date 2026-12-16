package p.studio.core.language;

import p.studio.api.automation.TaskIdentity;
import java.util.Map;

/** Application adapter to the existing language server; never a replacement compiler. */
public interface LanguageQueryPort {
    Map<String, Object> query(TaskIdentity task, String operation, Map<String, Object> parameters) throws Exception;
    default Map<String, Object> query(TaskIdentity task, String operation, Map<String, Object> parameters,
                                      LanguageQueryExecution execution) throws Exception {
        return query(task, operation, parameters);
    }
    void endTask(TaskIdentity task);
}
