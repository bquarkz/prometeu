package p.studio.api.ai;

import java.util.List;
import java.util.concurrent.*;
import java.util.function.*;

/** Asynchronous project-owned agent port. Callbacks may arrive on worker threads. */
public interface AgentConnection {
    enum State {
        DISCONNECTED,
        CONNECTING,
        CONNECTED,
        AUTHENTICATING,
        READY,
        FAILED,
        CLOSING,
        CLOSED
    }

    enum Kind {
        TEXT,
        ACTIVITY,
        TOOL
    }

    record Status(State state, String detail) {}

    /** Null fields in a tool update mean unchanged; empty content explicitly clears it. */
    record ToolUpdate(
            String id,
            String title,
            String category,
            String status,
            String input,
            String output,
            String content) {}

    record Event(String sessionId, Kind kind, String text, ToolUpdate tool) {
        public Event(String sessionId, Kind kind, String text) {
            this(sessionId, kind, text, null);
        }
    }

    record Choice(String id, String name, String kind) {}

    record Permission(String sessionId, String title, String details, List<Choice> choices) {
        public Permission(String sessionId, String title, List<Choice> choices) {
            this(sessionId, title, "", choices);
        }
    }

    record Turn(CompletionStage<Void> accepted, CompletionStage<String> completion) {}

    boolean available();

    /** Includes admission and finalization, not just the active ACP prompt. */
    default boolean busy() {
        return false;
    }

    default boolean servicesReady() {
        return true;
    }

    default CompletionStage<Void> recoverActivity() {
        return CompletableFuture.completedFuture(null);
    }

    Status status();

    AutoCloseable observe(Consumer<Status> listener);

    void events(Consumer<Event> listener);

    void permissions(Function<Permission, CompletionStage<String>> handler);

    CompletionStage<Void> connect(AcpSettings settings);

    CompletionStage<Void> login();

    CompletionStage<String> newSession();

    Turn prompt(String sessionId, String text);

    CompletionStage<Void> cancel(String sessionId);

    /** After transport failure, proves native work stopped before editing can resume. */
    default CompletionStage<Void> awaitQuiescence() {
        return closeAsync();
    }

    CompletionStage<Void> closeAsync();

    static AgentConnection unavailable() {
        return new AgentConnection() {
            private final Status status = new Status(State.DISCONNECTED, "");

            private <T> CompletionStage<T> missing() {
                return CompletableFuture.failedFuture(
                        new IllegalStateException("Agent integration unavailable"));
            }

            public boolean available() {
                return false;
            }

            public Status status() {
                return status;
            }

            public AutoCloseable observe(Consumer<Status> l) {
                l.accept(status);
                return () -> {};
            }

            public void events(Consumer<Event> l) {}

            public void permissions(Function<Permission, CompletionStage<String>> h) {}

            public CompletionStage<Void> connect(AcpSettings s) {
                return missing();
            }

            public CompletionStage<Void> login() {
                return missing();
            }

            public CompletionStage<String> newSession() {
                return missing();
            }

            public Turn prompt(String s, String t) {
                return new Turn(missing(), missing());
            }

            public CompletionStage<Void> cancel(String s) {
                return CompletableFuture.completedFuture(null);
            }

            public CompletionStage<Void> closeAsync() {
                return CompletableFuture.completedFuture(null);
            }
        };
    }
}
