package p.studio.ui.javafx.components;

import java.text.Normalizer;
import java.util.*;
import org.commonmark.node.*;
import org.commonmark.node.Node;
import org.commonmark.parser.Parser;

/** CommonMark to native text sections; never produces HTML or fetches resources. */
final class ConversationMarkdown {
    record Span(int start, int end, List<String> styles, String destination) {
        Span(int start, int end, List<String> styles) {
            this(start, end, styles, null);
        }
    }

    record Section(String text, boolean code, String language, List<Span> spans, String anchor) {
        Section(String text, boolean code, String language, List<Span> spans) {
            this(text, code, language, spans, null);
        }
    }

    private static final Parser PARSER = Parser.builder().build();
    private boolean interactive;
    private String destination;
    private String anchor;
    private final Set<String> anchors = new HashSet<>();
    private final List<Section> sections = new ArrayList<>();
    private final StringBuilder prose = new StringBuilder();
    private final List<Span> spans = new ArrayList<>();

    static List<Section> parse(String source) {
        var result = new ConversationMarkdown();
        result.visit(PARSER.parse(source), List.of(), 0);
        result.flush();
        return List.copyOf(result.sections);
    }

    static List<Section> parseInteractive(String source) {
        var result = new ConversationMarkdown();
        result.interactive = true;
        result.visit(PARSER.parse(source), List.of(), 0);
        result.flush();
        return List.copyOf(result.sections);
    }

    private void flush() {
        if (!prose.isEmpty()) {
            sections.add(
                    new Section(
                            prose.toString().stripTrailing(),
                            false,
                            "",
                            List.copyOf(spans),
                            anchor));
            prose.setLength(0);
            spans.clear();
            anchor = null;
        }
    }

    private void append(String text, List<String> styles) {
        int begin = prose.length();
        prose.append(text);
        if ((!styles.isEmpty() || destination != null) && !text.isEmpty())
            spans.add(new Span(begin, prose.length(), styles, destination));
    }

    private void visit(Node node, List<String> styles, int depth) {
        if (node instanceof FencedCodeBlock code) {
            flush();
            sections.add(new Section(code.getLiteral(), true, code.getInfo(), List.of()));
            return;
        }
        if (node instanceof IndentedCodeBlock code) {
            flush();
            sections.add(new Section(code.getLiteral(), true, "", List.of()));
            return;
        }
        if (node instanceof Text text) {
            append(text.getLiteral(), styles);
            return;
        }
        if (node instanceof Code code) {
            append(code.getLiteral(), plus(styles, "conversation-inline-code"));
            return;
        }
        if (node instanceof SoftLineBreak || node instanceof HardLineBreak) {
            append("\n", styles);
            return;
        }
        if (node instanceof HtmlInline html) {
            append(html.getLiteral(), styles);
            return;
        }
        if (node instanceof HtmlBlock html) {
            append(html.getLiteral(), styles);
            return;
        }
        if (node instanceof ThematicBreak) {
            append("────────\n", styles);
            return;
        }
        if (interactive && node instanceof Heading) {
            flush();
            var headingText = new StringBuilder();
            collectHeadingText(node, headingText);
            String base =
                    Normalizer.normalize(headingText.toString(), Normalizer.Form.NFC)
                            .strip()
                            .toLowerCase(Locale.ROOT)
                            .replaceAll("[^\\p{L}\\p{N}_ -]", "")
                            .replaceAll("\\s+", "-");
            anchor = base;
            for (int suffix = 1; !anchors.add(anchor); suffix++) anchor = base + "-" + suffix;
        }
        String previousDestination = destination;
        if (interactive && node instanceof Link link) destination = link.getDestination();
        var next = styles;
        if (node instanceof StrongEmphasis) next = plus(styles, "conversation-bold");
        if (node instanceof Emphasis) next = plus(styles, "conversation-italic");
        if (node instanceof Heading heading)
            next = plus(styles, "conversation-heading-" + Math.min(3, heading.getLevel()));
        if (node instanceof Link) next = plus(styles, "conversation-link");
        if (node instanceof ListItem) {
            String marker = "• ";
            if (node.getParent() instanceof OrderedList ordered) {
                int number = ordered.getMarkerStartNumber();
                for (var sibling = node.getPrevious();
                        sibling != null;
                        sibling = sibling.getPrevious()) number++;
                marker = number + ". ";
            }
            append("  ".repeat(depth) + marker, styles);
        }
        if (node instanceof BlockQuote) append("│ ", styles);
        for (var child = node.getFirstChild(); child != null; child = child.getNext())
            visit(child, next, depth + (node instanceof ListItem ? 1 : 0));
        if (node instanceof Link link && !interactive)
            append(" (" + link.getDestination() + ")", plus(styles, "conversation-link"));
        destination = previousDestination;
        if (node instanceof Image image) append(" (" + image.getDestination() + ")", styles);
        if (node instanceof Paragraph || node instanceof Heading || node instanceof BlockQuote)
            append(node.getParent() instanceof ListItem ? "\n" : "\n\n", List.of());
        if (interactive && node instanceof Heading) flush();
    }

    private static void collectHeadingText(Node node, StringBuilder text) {
        if (node instanceof Text value) text.append(value.getLiteral());
        else if (node instanceof Code value) text.append(value.getLiteral());
        else
            for (var child = node.getFirstChild(); child != null; child = child.getNext())
                collectHeadingText(child, text);
    }

    private static List<String> plus(List<String> values, String value) {
        var copy = new ArrayList<>(values);
        copy.add(value);
        return List.copyOf(copy);
    }
}
