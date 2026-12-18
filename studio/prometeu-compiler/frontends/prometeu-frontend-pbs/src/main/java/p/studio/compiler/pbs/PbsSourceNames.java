package p.studio.compiler.pbs;

import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.lexer.PbsTokenKind;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;

/** PBS source spelling only; decoded project identity belongs to the common resolver. */
public final class PbsSourceNames {
    private PbsSourceNames() {}

    public static String project(String name) {
        var diagnostics = DiagnosticSink.empty();
        var tokens = PbsLexer.lex(name, new FileId(0), diagnostics);
        if (diagnostics.isEmpty()
                && tokens.size() == 2
                && tokens.getFirst().kind() == PbsTokenKind.IDENTIFIER
                && tokens.getFirst().lexeme().equals(name)) return name;
        return "\""
                + name.replace("\\", "\\\\")
                        .replace("\"", "\\\"")
                        .replace("\n", "\\n")
                        .replace("\r", "\\r")
                        .replace("\t", "\\t")
                + "\"";
    }

    /** The ordinary string-literal decoder shared by expressions and project names. */
    public static String decodeString(String lexeme) {
        if (lexeme.length() < 2) return "";
        var raw = lexeme.substring(1, lexeme.length() - 1);
        var result = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char value = raw.charAt(i);
            if (value != '\\' || i + 1 >= raw.length()) {
                result.append(value);
                continue;
            }
            char next = raw.charAt(++i);
            switch (next) {
                case 'n' -> result.append('\n');
                case 'r' -> result.append('\r');
                case 't' -> result.append('\t');
                case '"' -> result.append('"');
                case '\\' -> result.append('\\');
                default -> result.append('\\').append(next); // Lexer owns invalid escapes.
            }
        }
        return result.toString();
    }
}
