package p.studio.ui.javafx.ai;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import p.studio.api.ai.AgentConnection;
import p.studio.ui.javafx.components.Conversation;

/** Project chat execution state; all mutations are dispatched onto its owner thread. */
final class AgentChats implements AutoCloseable {
    private static final class Chat {
        String session;
        final Conversation conversation = new Conversation();
        String activity = "";
        String lastRequest = "";
        boolean invalid;
    }

    private final LocalChats drafts;
    private final AgentConnection agent;
    private final Executor dispatch;
    private final Runnable changed;
    private final LongConsumer opened;
    private final Function<String, String> text;
    private final Map<Long, Chat> entries = new HashMap<>();
    private final AutoCloseable observation;
    private Long running;
    private boolean cancelling, closing, closed;
    private CompletableFuture<Void> settled = CompletableFuture.completedFuture(null);

    AgentChats(
            LocalChats drafts,
            AgentConnection agent,
            Executor dispatch,
            Runnable changed,
            LongConsumer opened,
            Function<String, String> text) {
        this.drafts = drafts;
        this.agent = agent;
        this.dispatch = dispatch;
        this.changed = changed;
        this.opened = opened;
        this.text = text;
        agent.events(event -> dispatch.execute(() -> event(event)));
        observation =
                agent.observe(status ->
                        dispatch.execute(() -> {
                            if (closed) return;
                            if (status.state() == AgentConnection.State.CONNECTING
                                    || status.state() == AgentConnection.State.FAILED
                                    || status.state() == AgentConnection.State.CLOSED)
                                entries.values().stream()
                                        .filter(c -> c.session != null)
                                        .forEach(c -> c.invalid = true);
                            changed.run();
                        }));
    }

    private Chat entry(long id) {
        return entries.computeIfAbsent(id, ignored -> new Chat());
    }

    boolean busy() {
        return running != null;
    }

    boolean running(long id) {
        return Objects.equals(running, id);
    }

    String runningTitle() {
        return running == null
                ? ""
                : drafts.chats().stream()
                        .filter(c -> c.id() == running)
                        .map(LocalChats.Chat::title)
                        .findFirst()
                        .orElse("");
    }

    boolean canSend(long id) {
        return !closing
                && !closed
                && !busy()
                && !agent.busy()
                && agent.servicesReady()
                && agent.available()
                && agent.status().state() == AgentConnection.State.READY
                && !entry(id).invalid
                && !drafts.draft(id).isBlank();
    }

    Conversation conversation(long id) {
        return entry(id).conversation;
    }

    String activity(long id) {
        return entry(id).invalid ? text.apply("ai.session.expired") : entry(id).activity;
    }

    String lastRequest(long id) {
        return entry(id).lastRequest;
    }

    void send(long id) {
        if (!canSend(id)) return;
        var chat = entry(id);
        String snapshot = drafts.draft(id);
        running = id;
        cancelling = false;
        settled = new CompletableFuture<>();
        chat.lastRequest = snapshot;
        chat.activity = text.apply("ai.working");
        chat.conversation.begin(snapshot);
        opened.accept(id);
        changed.run();
        CompletionStage<String> session;
        try {
            session =
                    chat.session == null
                            ? agent.newSession()
                            : CompletableFuture.completedFuture(chat.session);
        } catch (RuntimeException failure) {
            finish(id, null, failure);
            return;
        }
        session.whenComplete((sessionId, failure) ->
                dispatch.execute(() -> {
                    if (closed) return;
                    if (failure != null) {
                        finish(id, null, failure);
                        return;
                    }
                    chat.session = sessionId;
                    if (cancelling || closing) {
                        finish(id, "cancelled", null);
                        return;
                    }
                    try {
                        var turn = agent.prompt(sessionId, snapshot);
                        turn.accepted()
                                .whenComplete((v, f) ->
                                        dispatch.execute(() -> {
                                            if (!closed && f == null && entries.containsKey(id)) {
                                                chat.conversation.delivered();
                                                if (drafts.draft(id).equals(snapshot))
                                                    drafts.write(id, "");
                                                changed.run();
                                            }
                                        }));
                        turn.completion()
                                .whenComplete(
                                        (stop, f) -> dispatch.execute(() -> finish(id, stop, f)));
                    } catch (RuntimeException f) {
                        finish(id, null, f);
                    }
                }));
    }

    private void event(AgentConnection.Event event) {
        if (closed) return;
        for (var item : entries.entrySet())
            if (!item.getValue().invalid
                    && Objects.equals(running, item.getKey())
                    && Objects.equals(item.getValue().session, event.sessionId())) {
                var chat = item.getValue();
                if (event.kind() == AgentConnection.Kind.TEXT) chat.conversation.text(event.text());
                else if (event.kind() == AgentConnection.Kind.TOOL && event.tool() != null) {
                    var tool = event.tool();
                    chat.conversation.tool(
                            tool.id(),
                            tool.title(),
                            tool.category(),
                            tool.status(),
                            tool.input(),
                            tool.output(),
                            tool.content());
                } else {
                    String status =
                            event.text().equals("Working")
                                    ? text.apply("ai.working")
                                    : event.text();
                    chat.activity = status;
                }
                changed.run();
                return;
            }
    }

    private void finish(long id, String stop, Throwable failure) {
        if (closed || !Objects.equals(running, id)) return;
        var chat = entry(id);
        String outcome =
                failure != null
                        ? "error"
                        : switch (Objects.toString(stop, "unknown")) {
                            case "end_turn" -> "done";
                            case "cancelled" -> "cancelled";
                            case "max_tokens", "max_turn_requests" -> "limited";
                            case "refusal" -> "refused";
                            default -> "interrupted";
                        };
        chat.activity =
                failure == null
                        ? text.apply("ai." + outcome)
                        : text.apply("ai.error") + ": " + failureMessage(failure);
        chat.conversation.finish(
                outcome, failure == null ? Objects.toString(stop, "") : failureMessage(failure));
        running = null;
        cancelling = false;
        var done = settled;
        changed.run();
        done.complete(null);
    }

    CompletionStage<Void> cancel() {
        if (running == null) return CompletableFuture.completedFuture(null);
        cancelling = true;
        var chat = entry(running);
        var turnSettled = settled;
        chat.activity = text.apply("ai.cancelling");
        changed.run();
        if (chat.session == null) return turnSettled;
        var completed = new CompletableFuture<Void>();
        agent.cancel(chat.session)
                .whenComplete((v, f) ->
                        dispatch.execute(() -> {
                            if (f != null) {
                                chat.activity = text.apply("ai.error") + ": " + failureMessage(f);
                                changed.run();
                                completed.completeExceptionally(f);
                            } else
                                turnSettled.whenComplete((x, error) -> {
                                    if (error == null) completed.complete(null);
                                    else completed.completeExceptionally(error);
                                });
                        }));
        return completed;
    }

    CompletionStage<Void> delete(long id) {
        CompletionStage<Void> stop =
                Objects.equals(running, id) ? cancel() : CompletableFuture.completedFuture(null);
        var done = new CompletableFuture<Void>();
        stop.whenComplete((v, f) ->
                dispatch.execute(() -> {
                    if (closed) {
                        done.complete(null);
                        return;
                    }
                    if (f == null) {
                        entries.remove(id);
                        drafts.delete(id);
                        changed.run();
                        done.complete(null);
                    } else done.completeExceptionally(f);
                }));
        return done;
    }

    CompletionStage<Void> closeAgent() {
        closing = true;
        changed.run();
        return agent.closeAsync()
                .whenComplete((v, f) -> {
                    if (f != null)
                        dispatch.execute(() -> {
                            closing = false;
                            changed.run();
                        });
                });
    }

    boolean permissionFor(String session) {
        return !closed
                && !closing
                && !cancelling
                && running != null
                && Objects.equals(entry(running).session, session);
    }

    String permissionTitle(String session) {
        return permissionFor(session) ? runningTitle() : "";
    }

    static String failureMessage(Throwable failure) {
        while ((failure instanceof CompletionException || failure instanceof ExecutionException)
                && failure.getCause() != null) failure = failure.getCause();
        String value =
                Objects.toString(failure.getMessage(), failure.getClass().getSimpleName())
                        .replaceAll("(?i)(sk-[A-Za-z0-9_-]+|Bearer\\s+\\S+)", "[redacted]");
        return value.substring(0, Math.min(1000, value.length()));
    }

    @Override
    public void close() {
        closed = true;
        entries.clear();
        try {
            observation.close();
        } catch (Exception ignored) {
        }
        agent.events(e -> {});
        settled.complete(null);
    }
}
