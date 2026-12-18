package p.studio.ui.javafx.ai;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import org.junit.jupiter.api.Test;
import p.studio.api.ai.*;
import p.studio.ui.javafx.components.Conversation.Item;

class AgentChatsTest {
    private static final class Agent implements AgentConnection {
        Status status = new Status(State.READY, "");
        Consumer<Status> observer = s -> {};
        Consumer<Event> sink = e -> {};
        CompletableFuture<String> session = CompletableFuture.completedFuture("session");
        CompletableFuture<Void> ack = new CompletableFuture<>(),
                cancelled = new CompletableFuture<>();
        CompletableFuture<String> done = new CompletableFuture<>();
        String submitted;
        int prompts;

        public boolean available() {
            return true;
        }

        public Status status() {
            return status;
        }

        public AutoCloseable observe(Consumer<Status> o) {
            observer = o;
            o.accept(status);
            return () -> {};
        }

        void state(State s) {
            status = new Status(s, "");
            observer.accept(status);
        }

        public void events(Consumer<Event> s) {
            sink = s;
        }

        public void permissions(Function<Permission, CompletionStage<String>> h) {}

        public CompletionStage<Void> connect(AcpSettings s) {
            return CompletableFuture.completedFuture(null);
        }

        public CompletionStage<Void> login() {
            return CompletableFuture.completedFuture(null);
        }

        public CompletionStage<String> newSession() {
            return session;
        }

        public Turn prompt(String id, String value) {
            prompts++;
            submitted = value;
            return new Turn(ack, done);
        }

        public CompletionStage<Void> cancel(String id) {
            return cancelled;
        }

        public CompletionStage<Void> closeAsync() {
            return cancelled;
        }
    }

    private AgentChats model(LocalChats drafts, Agent agent) {
        return new AgentChats(drafts, agent, Runnable::run, () -> {}, drafts::select, key -> key);
    }

    private static String log(AgentChats model, long id) {
        return model.conversation(id).items().stream().map(Item::text).reduce("", String::concat);
    }

    @Test
    void selectedSnapshotClearsOnlyItsUnchangedDraftAndStreamsToItsOwnChat() {
        var drafts = new LocalChats();
        var a = drafts.create();
        drafts.write("A");
        var b = drafts.create();
        drafts.write("B");
        var agent = new Agent();
        var m = model(drafts, agent);
        m.send(b.id());
        assertEquals("B", agent.submitted);
        assertFalse(m.canSend(a.id()));
        drafts.select(a.id());
        agent.ack.complete(null);
        assertEquals("A", drafts.draft());
        assertEquals("", drafts.draft(b.id()));
        agent.sink.accept(
                new AgentConnection.Event("session", AgentConnection.Kind.TEXT, "answer B"));
        assertTrue(log(m, b.id()).contains("answer B"));
        assertFalse(log(m, a.id()).contains("answer B"));
        agent.done.complete("end_turn");
        assertFalse(m.busy());
        assertTrue(m.canSend(a.id()));
    }

    @Test
    void preDeliveryRejectionKeepsDraftAndLateFailurePreservesNewWriting() {
        var drafts = new LocalChats();
        var chat = drafts.create();
        drafts.write("first");
        var agent = new Agent();
        var m = model(drafts, agent);
        m.send(chat.id());
        agent.ack.completeExceptionally(new IllegalStateException("rejected"));
        agent.done.completeExceptionally(new IllegalStateException("rejected"));
        assertEquals("first", drafts.draft());
        assertTrue(log(m, chat.id()).contains("rejected"));
        agent.ack = new CompletableFuture<>();
        agent.done = new CompletableFuture<>();
        m.send(chat.id());
        drafts.write("new writing");
        agent.ack.complete(null);
        agent.done.completeExceptionally(new IllegalStateException("late failure"));
        assertEquals("new writing", drafts.draft());
        assertEquals("first", m.lastRequest(chat.id()));
    }

    @Test
    void cancelDuringSessionCreationDoesNotSendOrDiscardTheDraft() {
        var drafts = new LocalChats();
        var chat = drafts.create();
        drafts.write("keep");
        var agent = new Agent();
        agent.session = new CompletableFuture<>();
        var m = model(drafts, agent);
        m.send(chat.id());
        var stop = m.cancel();
        assertFalse(stop.toCompletableFuture().isDone());
        agent.session.complete("session");
        assertTrue(stop.toCompletableFuture().isDone());
        assertEquals(0, agent.prompts);
        assertEquals("keep", drafts.draft());
    }

    @Test
    void deletingRunningChatWaitsForTerminationAndKeepsOtherDrafts() {
        var drafts = new LocalChats();
        var a = drafts.create();
        drafts.write("A");
        var b = drafts.create();
        drafts.write("B");
        var agent = new Agent();
        var m = model(drafts, agent);
        m.send(b.id());
        var deleted = m.delete(b.id());
        assertEquals(2, drafts.chats().size());
        agent.cancelled.complete(null);
        assertFalse(deleted.toCompletableFuture().isDone());
        agent.done.complete("cancelled");
        assertTrue(deleted.toCompletableFuture().isDone());
        assertEquals(a, drafts.active());
        assertEquals("A", drafts.draft());
    }

    @Test
    void lostConnectionInvalidatesBoundChatsAndCloseFailureCanBeRetried() {
        var drafts = new LocalChats();
        var a = drafts.create();
        drafts.write("A");
        var agent = new Agent();
        var m = model(drafts, agent);
        m.send(a.id());
        agent.ack.complete(null);
        agent.done.complete("end_turn");
        drafts.write("next");
        agent.state(AgentConnection.State.FAILED);
        agent.state(AgentConnection.State.READY);
        assertFalse(m.canSend(a.id()));
        var b = drafts.create();
        drafts.write("new");
        assertTrue(m.canSend(b.id()));
        assertFalse(log(m, a.id()).isEmpty());
        var close = m.closeAgent();
        assertFalse(m.canSend(b.id()));
        agent.cancelled.completeExceptionally(new IllegalStateException("close failed"));
        assertTrue(close.toCompletableFuture().isCompletedExceptionally());
        assertTrue(m.canSend(b.id()));
    }

    @Test
    void stopReasonsPreserveLimitedRefusedAndInterruptedOutcomes() {
        var reasons =
                Map.of(
                        "end_turn",
                        "done",
                        "cancelled",
                        "cancelled",
                        "max_tokens",
                        "limited",
                        "max_turn_requests",
                        "limited",
                        "refusal",
                        "refused",
                        "future_reason",
                        "interrupted");
        for (var reason : reasons.entrySet()) {
            var drafts = new LocalChats();
            var chat = drafts.create();
            drafts.write("request");
            var agent = new Agent();
            var m = model(drafts, agent);
            m.send(chat.id());
            agent.ack.complete(null);
            agent.done.complete(reason.getKey());
            var terminal = m.conversation(chat.id()).items().getLast();
            assertEquals(reason.getValue(), terminal.state());
            assertTrue(terminal.text().contains(reason.getKey()));
            assertFalse(m.busy());
        }
    }
}
