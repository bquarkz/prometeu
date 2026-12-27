package p.studio.compiler.pbs;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import p.studio.compiler.models.FrontendDocumentLayout;
import p.studio.compiler.models.FrontendDocumentLayout.Indentation;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.lexer.PbsLexer.LayoutToken;
import p.studio.compiler.pbs.lexer.PbsTokenKind;

public final class PbsDocumentFormatter {
    private static final Indentation DEFAULT_INDENTATION = new Indentation(false, 4);
    private static final int MAX_INTERACTIVE_PREFIX = 4096;
    private static final int MAX_FORMAT_GROWTH = 4 * 1024 * 1024;
    private static final String INDENTATION_WARNING = "style.indentation";
    private static final Runnable NO_CANCELLATION = () -> {};

    private PbsDocumentFormatter() {}

    public static String format(String documentText) {
        String text = documentText == null ? "" : documentText;
        return prepare(text, NO_CANCELLATION)
                .format(DEFAULT_INDENTATION, NO_CANCELLATION)
                .orElse(text);
    }

    public static FrontendDocumentLayout.Snapshot prepare(String text, Runnable checkCancelled) {
        var lexed = PbsLexer.layoutTokens(text, checkCancelled);
        var tokens = lexed.tokens();
        var lines = new ArrayList<Line>();
        var openings = new ArrayList<Opening>();
        int depth = 0;
        int offset = 0;
        int tokenIndex = 0;
        LayoutToken previous = null;
        while (true) {
            checkCancelled.run();
            int start = offset;
            while (offset < text.length()
                    && text.charAt(offset) != '\n'
                    && text.charAt(offset) != '\r') {
                if (offset % 4096 == 0) checkCancelled.run();
                offset++;
            }
            int end = offset;
            int prefixStart = start == 0 && text.startsWith("\uFEFF") ? 1 : start;
            int prefixEnd = prefixStart;
            while (prefixEnd < end
                    && (text.charAt(prefixEnd) == ' ' || text.charAt(prefixEnd) == '\t')) {
                if (prefixEnd % 4096 == 0) checkCancelled.run();
                prefixEnd++;
            }
            boolean promotesEmbeddedBom =
                    start == 0
                            && prefixStart == 0
                            && prefixEnd > 0
                            && prefixEnd < end
                            && text.charAt(prefixEnd) == '\uFEFF';
            boolean protectedStart =
                    promotesEmbeddedBom
                            || previous != null
                                    && isOpaque(previous.kind())
                                    && (previous.end() > start
                                            || lexed.openLiteralAtEnd() && start == text.length());
            int depthAtStart = depth;
            int leadingClosers = 0;
            boolean seenCode = protectedStart;
            while (tokenIndex < tokens.size() && tokens.get(tokenIndex).start() < end) {
                if (tokenIndex % 4096 == 0) checkCancelled.run();
                var token = tokens.get(tokenIndex++);
                if (!seenCode && isCloser(token.kind())) {
                    leadingClosers++;
                } else if (token.kind() != PbsTokenKind.COMMENT) {
                    seenCode = true;
                }
                if (isOpener(token.kind())) {
                    depth++;
                    if (token.kind() == PbsTokenKind.LEFT_BRACE) {
                        openings.add(new Opening(token.end(), depth));
                    }
                } else if (isCloser(token.kind())) {
                    depth = Math.max(0, depth - 1);
                }
                previous = token;
            }
            boolean protectedEnd =
                    previous != null
                            && isOpaque(previous.kind())
                            && (previous.end() > end
                                    || previous.end() == end
                                            && (previous.kind() == PbsTokenKind.COMMENT
                                                    || lexed.openLiteralAtEnd()
                                                            && end == text.length()));
            lines.add(
                    new Line(
                            start,
                            end,
                            prefixStart,
                            prefixEnd,
                            depthAtStart,
                            leadingClosers,
                            depth,
                            protectedStart,
                            protectedEnd));
            if (end == text.length()) break;
            offset++;
            if (text.charAt(end) == '\r' && offset < text.length() && text.charAt(offset) == '\n')
                offset++;
        }
        checkCancelled.run();
        return new Layout(text, List.copyOf(lines), List.copyOf(openings));
    }

    private static boolean isOpaque(PbsTokenKind kind) {
        return kind == PbsTokenKind.STRING_LITERAL
                || kind == PbsTokenKind.DOC_TEXT_BLOCK
                || kind == PbsTokenKind.COMMENT;
    }

    private static boolean isOpener(PbsTokenKind kind) {
        return kind == PbsTokenKind.LEFT_BRACE || kind == PbsTokenKind.LEFT_PAREN;
    }

    private static boolean isCloser(PbsTokenKind kind) {
        return kind == PbsTokenKind.RIGHT_BRACE || kind == PbsTokenKind.RIGHT_PAREN;
    }

    private record Opening(int offset, int level) {}

    private record Line(
            int start,
            int end,
            int prefixStart,
            int prefixEnd,
            int depthAtStart,
            int leadingClosers,
            int depthAfter,
            boolean protectedStart,
            boolean protectedEnd) {
        boolean hasIndentationRule() {
            return !protectedStart && prefixEnd < end;
        }

        long expectedLength(Indentation indentation) {
            return (long) Math.max(0, depthAtStart - leadingClosers)
                    * indentation.charactersPerLevel();
        }

        boolean matches(String text, long expected, char character, Runnable checkCancelled) {
            if (prefixEnd - prefixStart != expected) return false;
            for (int i = prefixStart; i < prefixEnd; i++) {
                if (i % 4096 == 0) checkCancelled.run();
                if (text.charAt(i) != character) return false;
            }
            return true;
        }
    }

    private record Layout(String text, List<Line> lines, List<Opening> openings)
            implements FrontendDocumentLayout.Snapshot {
        @Override
        public OptionalInt afterOpening(int offset) {
            int index =
                    Collections.binarySearch(
                            openings,
                            new Opening(offset, 0),
                            java.util.Comparator.comparingInt(Opening::offset));
            return index < 0 ? OptionalInt.empty() : OptionalInt.of(openings.get(index).level());
        }

        @Override
        public OptionalInt beforeClosing(int offset, String character) {
            if (!"}".equals(character) || offset < 0 || offset > text.length())
                return OptionalInt.empty();
            var line = lineAt(offset);
            if (line.protectedStart() || offset < line.prefixStart() || offset > line.prefixEnd()) {
                return OptionalInt.empty();
            }
            return OptionalInt.of(Math.max(0, line.depthAtStart() - line.leadingClosers() - 1));
        }

        @Override
        public OptionalInt afterInsertingOpening(int offset, String character) {
            if (!"{".equals(character) || offset < 0 || offset > text.length())
                return OptionalInt.empty();
            var line = lineAt(offset);
            if (offset == line.end()) {
                return !line.protectedEnd()
                        ? OptionalInt.of(line.depthAfter() + 1)
                        : OptionalInt.empty();
            }
            if (offset > line.end()
                    || offset - line.start() >= MAX_INTERACTIVE_PREFIX
                    || offset > 0
                            && Character.isSurrogatePair(
                                    text.charAt(offset - 1), text.charAt(offset)))
                return OptionalInt.empty();
            return afterEditingLine(line.start(), text.substring(line.start(), offset) + character);
        }

        @Override
        public OptionalInt afterEditingLine(int lineStartOffset, String linePrefix) {
            if (lineStartOffset < 0
                    || lineStartOffset > text.length()
                    || linePrefix.length() > MAX_INTERACTIVE_PREFIX
                    || !linePrefix.endsWith("{")
                    || linePrefix.indexOf('\n') >= 0
                    || linePrefix.indexOf('\r') >= 0) return OptionalInt.empty();
            var line = lineAt(lineStartOffset);
            if (line.start() != lineStartOffset || line.protectedStart())
                return OptionalInt.empty();

            var tokens = PbsLexer.layoutTokens(linePrefix, NO_CANCELLATION).tokens();
            if (tokens.isEmpty() || tokens.getLast().kind() != PbsTokenKind.LEFT_BRACE)
                return OptionalInt.empty();
            int depth = line.depthAtStart();
            for (var token : tokens) {
                if (isOpener(token.kind())) depth++;
                else if (isCloser(token.kind())) depth = Math.max(0, depth - 1);
            }
            return OptionalInt.of(depth);
        }

        private Line lineAt(int offset) {
            int index =
                    Collections.binarySearch(
                            lines,
                            new Line(offset, 0, 0, 0, 0, 0, 0, false, false),
                            java.util.Comparator.comparingInt(Line::start));
            return lines.get(index >= 0 ? index : -index - 2);
        }

        @Override
        public Optional<String> format(Indentation indentation, Runnable checkCancelled) {
            long resultLength = text.length();
            for (var line : lines) {
                checkCancelled.run();
                if (line.hasIndentationRule()) {
                    resultLength +=
                            line.expectedLength(indentation)
                                    - (line.prefixEnd() - line.prefixStart());
                }
            }
            if (resultLength
                    > Math.min(Integer.MAX_VALUE, (long) text.length() + MAX_FORMAT_GROWTH)) {
                return Optional.empty();
            }
            var formatted = new StringBuilder((int) resultLength);
            int copied = 0;
            for (var line : lines) {
                checkCancelled.run();
                if (!line.hasIndentationRule()) continue;
                long expected = line.expectedLength(indentation);
                if (line.matches(text, expected, indentation.character(), checkCancelled)) continue;
                formatted
                        .append(text, copied, line.prefixStart())
                        .repeat(indentation.character(), Math.toIntExact(expected));
                copied = line.prefixEnd();
            }
            return Optional.of(
                    copied == 0 && formatted.isEmpty()
                            ? text
                            : formatted.append(text, copied, text.length()).toString());
        }

        @Override
        public List<FrontendDocumentLayout.Warning> warnings(
                Indentation indentation, int limit, Runnable checkCancelled) {
            var warnings = new ArrayList<FrontendDocumentLayout.Warning>();
            for (int index = 0; index < lines.size() && warnings.size() < limit; index++) {
                checkCancelled.run();
                var line = lines.get(index);
                if (!line.hasIndentationRule()) continue;
                long expected = line.expectedLength(indentation);
                if (line.matches(text, expected, indentation.character(), checkCancelled)) continue;
                int start = line.prefixStart();
                int end =
                        line.prefixEnd() == start
                                ? start + Character.charCount(text.codePointAt(start))
                                : line.prefixEnd();
                String unit =
                        indentation.tabs()
                                ? (expected == 1 ? "tab" : "tabs")
                                : (expected == 1 ? "space" : "spaces");
                warnings.add(
                        new FrontendDocumentLayout.Warning(
                                index,
                                start - line.start(),
                                end - line.start(),
                                INDENTATION_WARNING,
                                "Expected %d %s of indentation".formatted(expected, unit)));
            }
            return List.copyOf(warnings);
        }
    }
}
