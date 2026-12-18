package p.studio.api.automation;

import java.nio.file.Path;
import java.util.Optional;
import p.studio.api.operation.OperationSubscription;

/** Connection assistance only. Preparation never grants project authority. */
public interface AgentConnectionGuide {
    enum State {
        UNAVAILABLE,
        WAITING_FOR_ACCESS,
        CONNECTED,
        RECONNECTING
    }

    default boolean supportsPreparation() {
        return false;
    }

    default State state(Path root) {
        return endpoint().isPresent() ? State.WAITING_FOR_ACCESS : State.UNAVAILABLE;
    }

    default AgentIntegrationPreparation.Result prepare(Path root) {
        return new AgentIntegrationPreparation.Result(false, "Preparation unavailable");
    }

    default AgentIntegrationPreparation.Result preparationStatus(Path root) {
        return new AgentIntegrationPreparation.Result(false, "");
    }

    Optional<String> endpoint();

    /** Permanent registration guidance only; never returns credentials. */
    String configuration(Path openProjectRoot);

    OperationSubscription subscribe(Runnable changed);

    static AgentConnectionGuide unavailable() {
        return new AgentConnectionGuide() {
            public Optional<String> endpoint() {
                return Optional.empty();
            }

            public String configuration(Path root) {
                throw new IllegalStateException("Connection unavailable");
            }

            public OperationSubscription subscribe(Runnable changed) {
                changed.run();
                return () -> {};
            }
        };
    }
}
