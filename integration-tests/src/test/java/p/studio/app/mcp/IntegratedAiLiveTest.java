package p.studio.app.mcp;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.ai.*;
import p.studio.api.automation.AgentIntegrationPreparation;
import p.studio.app.acp.CodexAcpConnection;
import p.studio.app.install.ManagedStudioInstallation;
import p.studio.core.project.preferences.JsonAgentSettingsStore;

/**
 * Opt-in real adapter/model. Uses existing authentication only, never copies or prints credentials.
 */
@Tag("integration")
class IntegratedAiLiveTest extends IntegratedAiMcpFixture {
    @TempDir Path installation;

    @Test
    void openingProvidesContextAndIntegratedActivityQueriesWithoutGrantButtons() throws Exception {
        verifyIntegratedActivity();
    }

    @Override
    protected AgentIntegrationPreparation preparation() throws Exception {
        ManagedStudioInstallation.install(
                Path.of(System.getProperty("studio.test.distribution")), installation);
        return new StudioAgentPreparation(installation, json);
    }

    @Override
    protected AgentConnection peer(Supplier<String> ignored, Executor executor) {
        return new CodexAcpConnection(root, json);
    }

    @Override
    protected AcpSettings settings() {
        String executable = System.getProperty("studio.test.codexAcp", "");
        return executable.isBlank()
                ? new JsonAgentSettingsStore(
                                Path.of(
                                        System.getProperty("user.home"),
                                        ".prometeu-studio",
                                        "ai-settings.json"),
                                json)
                        .load()
                : new AcpSettings(executable, List.of());
    }

    @Override
    protected long promptTimeoutSeconds() {
        return 180;
    }
}
