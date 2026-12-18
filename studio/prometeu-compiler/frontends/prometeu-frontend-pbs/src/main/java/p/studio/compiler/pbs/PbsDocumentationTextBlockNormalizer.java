package p.studio.compiler.pbs;

import java.util.ArrayList;
import java.util.List;
import p.studio.compiler.pbs.ast.PbsAst;

public final class PbsDocumentationTextBlockNormalizer {
    private static final String DELIMITER = "\"\"\"";

    private PbsDocumentationTextBlockNormalizer() {}

    public static String fromAttributes(Iterable<PbsAst.Attribute> attributes) {
        for (var attr : attributes) {
            if (!attr.name().equals("Doc") || attr.arguments().isEmpty()) continue;
            for (var arg : attr.arguments())
                if (arg.name().equals("markdown")
                        && arg.value() instanceof PbsAst.AttributeDocTextBlockValue doc)
                    return normalizeLexeme(doc.value());
        }
        return "";
    }

    public static String codeFromAttributes(Iterable<PbsAst.Attribute> attributes) {
        for (var attr : attributes)
            if (attr.name().equals("Doc"))
                for (var arg : attr.arguments())
                    if (arg.name().equals("code")
                            && arg.value() instanceof PbsAst.AttributeStringValue code)
                        return PbsSourceNames.decodeString(code.value());
        return "";
    }

    public static String normalizeLexeme(final String lexeme) {
        if (lexeme == null
                || !lexeme.startsWith(DELIMITER)
                || !lexeme.endsWith(DELIMITER)
                || lexeme.length() < 6) {
            return "";
        }
        return normalizeContent(
                lexeme.substring(DELIMITER.length(), lexeme.length() - DELIMITER.length()));
    }

    public static String normalizeContent(final String rawContent) {
        final var lines =
                splitLines(
                        rawContent == null
                                ? ""
                                : rawContent.replace("\r\n", "\n").replace('\r', '\n'));
        removeIncidentalBoundaryLines(lines);
        final int commonIndent = commonIndent(lines);
        if (commonIndent > 0) {
            for (int i = 0; i < lines.size(); i++) {
                final var line = lines.get(i);
                if (line.isBlank()) {
                    lines.set(i, "");
                } else {
                    lines.set(i, line.substring(Math.min(commonIndent, leadingWhitespace(line))));
                }
            }
        }
        return String.join("\n", lines);
    }

    private static List<String> splitLines(final String text) {
        final var lines = new ArrayList<String>();
        final var parts = text.split("\n", -1);
        for (final var part : parts) {
            lines.add(part);
        }
        return lines;
    }

    private static void removeIncidentalBoundaryLines(final List<String> lines) {
        if (!lines.isEmpty() && lines.getFirst().isBlank()) {
            lines.removeFirst();
        }
        if (!lines.isEmpty() && lines.getLast().isBlank()) {
            lines.removeLast();
        }
    }

    private static int commonIndent(final List<String> lines) {
        var common = Integer.MAX_VALUE;
        for (final var line : lines) {
            if (line.isBlank()) {
                continue;
            }
            common = Math.min(common, leadingWhitespace(line));
        }
        return common == Integer.MAX_VALUE ? 0 : common;
    }

    private static int leadingWhitespace(final String line) {
        var count = 0;
        while (count < line.length() && Character.isWhitespace(line.charAt(count))) {
            count++;
        }
        return count;
    }
}
