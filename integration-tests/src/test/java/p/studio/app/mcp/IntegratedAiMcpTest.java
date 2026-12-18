package p.studio.app.mcp;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.*;
import java.util.function.*;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import p.studio.api.ai.*;
import p.studio.api.automation.AgentIntegrationPreparation;

/** Controlled AgentConnection peer, real authenticated HTTP MCP and compiler; no model/ACP wire. */
@Tag("integration")
class IntegratedAiMcpTest extends IntegratedAiMcpFixture {
    @Test
    void openingProvidesContextAndIntegratedActivityQueriesWithoutGrantButtons() throws Exception {
        verifyIntegratedActivity();
    }

    @Override
    protected AgentIntegrationPreparation preparation() throws Exception {
        return new AgentIntegrationPreparation() {
            public Result prepare(Path root) {
                return new Result(true, "controlled fixture preparation");
            }

            public Result status(Path root) {
                return prepare(root);
            }
        };
    }

    @Override
    protected AgentConnection peer(Supplier<String> work, Executor executor) {
        return new Peer(work, executor);
    }

    @Override
    protected AcpSettings settings() {
        return new AcpSettings("controlled-peer", List.of());
    }

    @Override
    protected long promptTimeoutSeconds() {
        return 25;
    }

    static final class Peer implements AgentConnection {
        final Supplier<String> work;
        final Executor executor;
        Consumer<Event> events = e -> {};

        Peer(Supplier<String> work, Executor executor) {
            this.work = work;
            this.executor = executor;
        }

        public boolean available() {
            return true;
        }

        public Status status() {
            return new Status(State.READY, "");
        }

        public AutoCloseable observe(Consumer<Status> l) {
            l.accept(status());
            return () -> {};
        }

        public void events(Consumer<Event> l) {
            events = l;
        }

        public void permissions(Function<Permission, CompletionStage<String>> h) {}

        public CompletionStage<Void> connect(AcpSettings s) {
            return CompletableFuture.completedFuture(null);
        }

        public CompletionStage<Void> login() {
            throw new AssertionError("No login in controlled test");
        }

        public CompletionStage<String> newSession() {
            return CompletableFuture.completedFuture("controlled-session");
        }

        public Turn prompt(String session, String text) {
            return new Turn(
                    CompletableFuture.completedFuture(null),
                    CompletableFuture.supplyAsync(
                            () -> {
                                var reason = work.get();
                                events.accept(
                                        new Event(session, Kind.TEXT, "tool result received"));
                                return reason;
                            },
                            executor));
        }

        public CompletionStage<Void> cancel(String s) {
            return CompletableFuture.completedFuture(null);
        }

        public CompletionStage<Void> closeAsync() {
            return CompletableFuture.completedFuture(null);
        }
    }
}
