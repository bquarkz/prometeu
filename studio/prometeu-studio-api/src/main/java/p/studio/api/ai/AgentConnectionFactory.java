package p.studio.api.ai;

import java.nio.file.Path;

@FunctionalInterface
public interface AgentConnectionFactory {
    AgentConnection create(Path projectRoot);
}
