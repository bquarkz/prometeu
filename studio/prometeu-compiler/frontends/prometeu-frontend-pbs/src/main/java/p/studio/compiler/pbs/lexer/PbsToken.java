package p.studio.compiler.pbs.lexer;

public record PbsToken(
        PbsTokenKind kind,
        String lexeme,
        int start,
        int end) {
}
