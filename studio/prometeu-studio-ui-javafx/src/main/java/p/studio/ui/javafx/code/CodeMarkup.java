package p.studio.ui.javafx.code;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Lexical presentation for formats that do not require a language service. */
final class CodeMarkup {
    private static final int MAX_SPANS = 12_000;
    private static final int MAX_LOOKAHEAD = 256;
    private static final int MAX_MARKDOWN_LENGTH = 131_072;

    record Span(int start, int end, String style) {}

    private CodeMarkup() {}

    static String language(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".json") || lower.endsWith(".ndjson")) {
            return "json";
        }
        return lower.endsWith(".md") ? "markdown" : null;
    }

    static List<Span> scan(String text, String language) {
        return switch (language) {
            case "json" -> json(text);
            case "markdown" -> markdown(prefix(text));
            default -> List.of();
        };
    }

    private static String prefix(String text) {
        if (text.length() <= MAX_MARKDOWN_LENGTH) {
            return text;
        }
        int end =
                Character.isHighSurrogate(text.charAt(MAX_MARKDOWN_LENGTH - 1))
                        ? MAX_MARKDOWN_LENGTH - 1
                        : MAX_MARKDOWN_LENGTH;
        return text.substring(0, end);
    }

    private static List<Span> json(String text) {
        var spans = new ArrayList<Span>();
        for (int i = 0; i < text.length() && spans.size() < MAX_SPANS; ) {
            int start = i;
            char current = text.charAt(i++);
            String role;
            if (current == '"') {
                boolean escaped = false;
                while (i < text.length()) {
                    char next = text.charAt(i);
                    if (next == '\n' || next == '\r') {
                        break;
                    }
                    i++;
                    if (next == '"' && !escaped) {
                        break;
                    }
                    escaped = next == '\\' && !escaped;
                }
                int after = i;
                while (after < text.length()
                        && (text.charAt(after) == ' ' || text.charAt(after) == '\t')) {
                    after++;
                }
                role = after < text.length() && text.charAt(after) == ':' ? "property" : "string";
            } else if (current == '-' || digit(current)) {
                while (i < text.length() && ("0123456789.eE+-".indexOf(text.charAt(i)) >= 0)) {
                    i++;
                }
                role = "number";
            } else if (Character.isLetter(current)) {
                while (i < text.length() && Character.isLetter(text.charAt(i))) {
                    i++;
                }
                role =
                        i - start <= 5
                                        && switch (text.substring(start, i)) {
                                            case "true", "false", "null" -> true;
                                            default -> false;
                                        }
                                ? "keyword"
                                : null;
            } else {
                role = "{}[],:".indexOf(current) >= 0 ? "punctuation" : null;
            }
            if (role != null) {
                spans.add(new Span(start, i, "code-token-" + role));
            }
        }
        return List.copyOf(spans);
    }

    private static boolean digit(char value) {
        return value >= '0' && value <= '9';
    }

    private static List<Span> markdown(String text) {
        var spans = new ArrayList<Span>();
        char fence = 0;
        int fenceLength = 0;
        for (int start = 0; start < text.length() && spans.size() < MAX_SPANS; ) {
            int end = text.indexOf('\n', start);
            if (end < 0) {
                end = text.length();
            }
            int marker = start;
            while (marker < end && marker - start < 3 && text.charAt(marker) == ' ') {
                marker++;
            }
            char candidate = marker < end ? text.charAt(marker) : 0;
            int run =
                    candidate == '`' || candidate == '~'
                            ? repetitions(text, marker, end, candidate)
                            : 0;
            if (fence != 0 || run >= 3) {
                if (fence == 0) {
                    fence = candidate;
                    fenceLength = run;
                } else if (candidate == fence
                        && run >= fenceLength
                        && blank(text, marker + run, end)) {
                    fence = 0;
                }
                if (start < end) {
                    spans.add(new Span(start, end, "code-token-string"));
                }
            } else if (heading(text, marker, end)) {
                spans.add(new Span(marker, end, "code-token-heading"));
            } else {
                inline(text, start, end, spans);
            }
            start = end + 1;
        }
        return List.copyOf(spans);
    }

    private static boolean heading(String text, int start, int end) {
        int count = repetitions(text, start, end, '#');
        return count >= 1
                && count <= 6
                && (start + count == end || text.charAt(start + count) == ' ');
    }

    private static void inline(String text, int start, int end, List<Span> spans) {
        for (int i = start; i < end && spans.size() < MAX_SPANS; ) {
            char marker = text.charAt(i);
            int next = i + 1;
            String role = null;
            if (marker == '\\') {
                i = Math.min(end, i + 2);
                continue;
            }
            int limit = Math.min(end, i + MAX_LOOKAHEAD);
            if (marker == '`' || marker == '*' || marker == '_') {
                int count = Math.min(2, repetitions(text, i, limit, marker));
                if (i + count < end && !Character.isWhitespace(text.charAt(i + count))) {
                    int close = findDelimiter(text, i + count + 1, limit, marker, count);
                    if (close >= 0) {
                        next = close + count;
                        role = marker == '`' ? "string" : "emphasis";
                    }
                }
            } else if (marker == '[') {
                int labelEnd = findDelimiter(text, i + 1, limit, ']', 1);
                if (labelEnd >= 0 && labelEnd + 1 < limit && text.charAt(labelEnd + 1) == '(') {
                    int close = findDelimiter(text, labelEnd + 2, limit, ')', 1);
                    if (close >= 0) {
                        next = close + 1;
                        role = "link";
                    }
                }
            }
            if (role != null) {
                spans.add(new Span(i, next, "code-token-" + role));
            }
            i = next;
        }
    }

    private static int repetitions(String text, int start, int end, char character) {
        int i = start;
        while (i < end && text.charAt(i) == character) {
            i++;
        }
        return i - start;
    }

    private static boolean blank(String text, int start, int end) {
        for (int i = start; i < end; i++) {
            if (!Character.isWhitespace(text.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static int findDelimiter(String text, int start, int end, char delimiter, int count) {
        for (int i = start; i <= end - count; i++) {
            if (text.charAt(i) == '\\') {
                i++;
            } else if (text.charAt(i) == delimiter
                    && (count == 1 || text.charAt(i + 1) == delimiter)) {
                return i;
            }
        }
        return -1;
    }
}
