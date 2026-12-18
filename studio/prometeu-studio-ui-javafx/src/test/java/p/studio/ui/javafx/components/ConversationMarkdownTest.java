package p.studio.ui.javafx.components;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class ConversationMarkdownTest {
    @Test
    void markdownProducesStyledProseAndLiteralCodeWithoutHtmlExecution() {
        var sections =
                ConversationMarkdown.parse(
                        "# Title\n\n**bold** and *italic* [guide](https://example.org)\n\n1. first\n2. second\n\n```java\nreturn 1;\n```\n\n<script>alert(1)</script>");
        assertEquals(3, sections.size());
        assertTrue(sections.getFirst().text().contains("1. first"));
        assertTrue(
                sections.getFirst().spans().stream()
                        .anyMatch(s -> s.styles().contains("conversation-bold")));
        assertTrue(sections.getFirst().text().contains("guide (https://example.org)"));
        assertTrue(sections.get(1).code());
        assertEquals("return 1;\n", sections.get(1).text());
        assertEquals("java", sections.get(1).language());
        assertTrue(sections.getLast().text().contains("<script>"));
    }

    @Test
    void interactiveMarkdownRetainsLinkDestinationsAndUniqueHeadingAnchors() {
        var sections =
                ConversationMarkdown.parseInteractive(
                        "# Olá, `World`!\n\nRead [the **guide**](doc:page/a%20b#start).\n\n# Olá, World!\n\n```pbs\nwide code\n```");
        assertEquals("olá-world", sections.getFirst().anchor());
        assertTrue(sections.stream().anyMatch(s -> "olá-world-1".equals(s.anchor())));
        var prose = sections.get(1);
        var links = prose.spans().stream().filter(s -> s.destination() != null).toList();
        assertEquals(2, links.size());
        assertTrue(links.stream().allMatch(s -> s.destination().equals("doc:page/a%20b#start")));
        assertFalse(prose.text().contains("doc:page"));
        assertEquals("wide code\n", sections.getLast().text());
        assertTrue(sections.getLast().code());
    }

    @Test
    void incompleteFenceRemainsLiteralCodeDuringStreaming() {
        var result = ConversationMarkdown.parse("Before\n\n```pbs\nprint(123);");
        assertEquals(2, result.size());
        assertTrue(result.getLast().code());
        assertEquals("print(123);\n", result.getLast().text());
    }
}
