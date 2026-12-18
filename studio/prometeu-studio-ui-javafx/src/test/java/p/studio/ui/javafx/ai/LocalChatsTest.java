package p.studio.ui.javafx.ai;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class LocalChatsTest {
    @Test
    void conversationsHaveIndependentDraftsAndStableIdentityAcrossRename() {
        var chats = new LocalChats();
        assertNull(chats.active());
        assertEquals("", chats.draft());
        assertTrue(chats.chats().isEmpty());
        assertThrows(IllegalStateException.class, () -> chats.write("unowned"));
        var a = chats.create();
        chats.write("A\ntexto com espaços  ");
        var b = chats.create();
        assertEquals("", chats.draft());
        chats.write("B · personagem");
        chats.select(a.id());
        assertEquals("A\ntexto com espaços  ", chats.draft());
        chats.rename(a.id(), "  Personagem  ");
        assertEquals(a.id(), chats.active().id());
        assertEquals("Personagem", chats.active().title());
        assertEquals("A\ntexto com espaços  ", chats.draft());
        chats.select(b.id());
        assertEquals("B · personagem", chats.draft());
        assertThrows(IllegalArgumentException.class, () -> chats.rename(b.id(), " \n "));
        assertEquals(b, chats.active());
        assertEquals("B · personagem", chats.draft());
    }

    @Test
    void deletionSelectsNextThenPreviousAndOnlyRemovesTheTarget() {
        var chats = new LocalChats();
        var a = chats.create();
        chats.write("A");
        var b = chats.create();
        chats.write("B");
        var c = chats.create();
        chats.write("C");
        chats.select(b.id());
        chats.delete(b.id());
        assertEquals(c, chats.active());
        assertEquals("C", chats.draft());
        chats.delete(c.id());
        assertEquals(a, chats.active());
        assertEquals("A", chats.draft());
        var d = chats.create();
        chats.write("D");
        chats.delete(a.id());
        assertEquals(d, chats.active());
        assertEquals("D", chats.draft());
        chats.delete(d.id());
        assertNull(chats.active());
        assertTrue(chats.chats().isEmpty());
        assertEquals("", chats.draft());
    }

    @Test
    void invalidTargetsDoNotChangeSelectionOrText() {
        var chats = new LocalChats();
        var a = chats.create();
        chats.write("keep");
        assertThrows(IllegalArgumentException.class, () -> chats.select(999));
        assertThrows(IllegalArgumentException.class, () -> chats.delete(999));
        assertThrows(IllegalArgumentException.class, () -> chats.rename(999, "title"));
        assertEquals(a, chats.active());
        assertEquals("keep", chats.draft());
    }

    @Test
    void closingDiscardsStateAndAnotherProjectIsIndependent() {
        var first = new LocalChats();
        first.create();
        first.write("secret draft");
        var other = new LocalChats();
        assertTrue(other.chats().isEmpty());
        first.close();
        assertTrue(first.chats().isEmpty());
        assertNull(first.active());
        assertEquals("", first.draft());
        assertThrows(IllegalStateException.class, first::create);
        other.create();
        assertEquals("", other.draft());
    }
}
