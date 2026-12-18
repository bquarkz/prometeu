package p.studio.ui.javafx.components;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class ConversationTest {
    @Test
    void interleavedToolsSealBubblesAndMergeSnapshotsWithoutMovingItems() {
        var c = new Conversation();
        c.begin("help");
        c.delivered();
        c.text("Before");
        c.tool("a", "Search", "search", "pending", "query", null, null);
        var sealed = c.items().get(1);
        c.text("After");
        c.tool("a", null, null, "in_progress", null, null, "partial");
        c.tool("b", "Read", "read", "pending", null, null, null);
        c.tool("a", null, null, "completed", null, "result", "final");
        assertEquals(sealed, c.items().get(1));
        assertFalse(sealed.streaming());
        var tool = c.items().get(2);
        assertEquals("Search", tool.title());
        assertEquals("query", tool.input());
        assertEquals("final", tool.text());
        assertEquals("result", tool.output());
        assertEquals("After", c.items().get(3).text());
        c.finish("done", "");
        assertEquals("interrupted", c.items().get(4).state());
        assertEquals("sent", c.items().getFirst().state());
    }

    @Test
    void failureAndLateDeltasNeverRewriteFinalMessages() {
        var c = new Conversation();
        c.begin("request");
        c.text("partial");
        c.finish("error", "disconnected");
        var finalItems = c.items();
        c.text("late");
        c.tool("late", "late", null, null, null, null, null);
        assertEquals(finalItems, c.items());
        assertEquals("failed", c.items().getFirst().state());
        assertFalse(c.items().get(1).streaming());
    }

    @Test
    void partialUpdatesCanClearContentButOmittedContentIsPreserved() {
        var c = new Conversation();
        c.begin("tools");
        c.tool("a", "A", "read", "pending", "input", null, "initial");
        c.tool("a", null, null, "in_progress", null, null, null);
        assertEquals("initial", c.items().get(1).text());
        c.tool("a", null, null, "completed", null, null, "");
        assertEquals("", c.items().get(1).text());
        assertEquals("input", c.items().get(1).input());
    }

    @Test
    void fullBudgetPreservesOmittedFieldsAndDoesNotCreateEmptyBalloons() {
        var c = new Conversation();
        c.begin("request");
        c.tool("a", "A", "read", "pending", "preserved input", null, null);
        c.tool("b", "B", null, "pending", null, "x".repeat(64_000), "x".repeat(64_000));
        c.tool("c", "C", null, "pending", null, "x".repeat(64_000), "x".repeat(64_000));
        c.tool("a", "new title", null, "completed", null, null, null);
        assertEquals("preserved input", c.items().get(1).input());
        int size = c.items().size();
        c.text("no budget remains");
        assertEquals(size, c.items().size());
        assertTrue(c.limited());
    }

    @Test
    void truncationNeverLeavesHalfOfASurrogatePair() {
        var c = new Conversation();
        c.begin("request");
        c.text("x".repeat(63_999) + "😀");
        var value = c.items().getLast().text();
        assertEquals(63_999, value.length());
        assertFalse(Character.isHighSurrogate(value.charAt(value.length() - 1)));
        assertTrue(c.items().getLast().truncated());
    }

    @Test
    void historyRetiresWholeTurnsAndActiveContentHasAnExplicitBound() {
        var c = new Conversation();
        for (int i = 0; i < 25; i++) {
            c.begin("prompt" + i);
            c.delivered();
            c.text("x".repeat(60_000));
            c.finish("done", "");
        }
        assertTrue(c.discarded() > 0);
        assertEquals(Conversation.Role.USER, c.items().getFirst().role());
        c.begin("active");
        c.text("x".repeat(100_000));
        assertEquals(Conversation.ITEM_CHAR_LIMIT, c.items().getLast().text().length());
        assertTrue(c.items().getLast().truncated());
        assertTrue(c.limited());
        for (int i = 0; i < 300; i++)
            c.tool("t" + i, "Tool", null, "pending", null, null, "x".repeat(4000));
        assertTrue(
                c.items().stream().filter(i -> i.turn() == c.items().getLast().turn()).count()
                        <= Conversation.TURN_ITEM_LIMIT);
        assertTrue(
                c.items().stream()
                                .mapToInt(i ->
                                        i.text().length()
                                                + i.input().length()
                                                + i.output().length()
                                                + i.title().length())
                                .sum()
                        <= 401_000);
    }
}
