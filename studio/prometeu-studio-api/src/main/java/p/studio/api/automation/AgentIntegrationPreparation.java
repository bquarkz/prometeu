package p.studio.api.automation;

import java.nio.file.Path;

/** Machine-local client setup, independent of granting project authority. */
public interface AgentIntegrationPreparation {
    Result prepare(Path projectRoot);

    default Result status(Path projectRoot) {
        return new Result(false, "Prepare the assistant for this project.");
    }

    record Result(boolean ready, String message) {}

    static AgentIntegrationPreparation unavailable() {
        return root -> new Result(false, "Prepare the assistant from an installed Studio.");
    }
}
