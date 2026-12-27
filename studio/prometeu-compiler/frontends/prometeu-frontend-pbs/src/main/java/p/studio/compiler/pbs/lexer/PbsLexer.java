package p.studio.compiler.pbs.lexer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.diagnostics.Diagnostics;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

public final class PbsLexer {
    private static final Map<String, PbsTokenKind> KEYWORDS = buildKeywords();
    private static final Runnable NO_CANCELLATION = () -> {};

    private enum LexerState {
        DEFAULT,
        IDENTIFIER,
        NUMBER,
        STRING,
        DOC_TEXT_BLOCK,
        LINE_COMMENT
    }

    private final String source;
    private final FileId fileId;
    private final DiagnosticSink diagnostics;
    private final Runnable checkCancelled;
    private final ArrayList<PbsToken> tokens = new ArrayList<>();

    private final ArrayList<LayoutToken> layoutTokens;
    private boolean openLiteralAtEnd;
    private Predicate<LayoutToken> stopAfterToken;

    private int nextCancellationCheck = 4096;
    private int start;
    private int current;
    private int startByte;
    private int currentByte;
    private LexerState state = LexerState.DEFAULT;

    private PbsLexer(
            final String source,
            final FileId fileId,
            final DiagnosticSink diagnostics,
            Runnable checkCancelled,
            boolean layout) {
        this.layoutTokens = layout ? new ArrayList<>() : null;
        this.source = source == null ? "" : source;
        this.fileId = fileId;
        this.diagnostics = diagnostics;
        this.checkCancelled = checkCancelled;
    }

    public static ReadOnlyList<PbsToken> lex(
            final String source, final FileId fileId, final DiagnosticSink diagnostics) {
        return lex(source, fileId, diagnostics, Integer.MAX_VALUE, NO_CANCELLATION);
    }

    /** Reads a bounded prefix of whole tokens, followed by the EOF sentinel. */
    public static ReadOnlyList<PbsToken> lex(
            final String source,
            final FileId fileId,
            final DiagnosticSink diagnostics,
            int limit,
            Runnable checkCancelled) {
        checkCancelled.run();
        final var lexer = new PbsLexer(source, fileId, diagnostics, checkCancelled, false);
        final var tokens = lexer.lexInternal(limit);
        checkCancelled.run();
        return tokens;
    }

    public record LayoutToken(PbsTokenKind kind, int start, int end) {}

    public record LayoutLexing(List<LayoutToken> tokens, boolean openLiteralAtEnd) {}

    /**
     * Layout uses UTF-16 offsets and includes unfinished opaque tokens. Compiler tokens retain byte
     * offsets.
     */
    public static LayoutLexing layoutTokens(String source, Runnable checkCancelled) {
        checkCancelled.run();
        var lexer =
                new PbsLexer(source, FileId.none(), DiagnosticSink.empty(), checkCancelled, true);
        lexer.lexInternal(Integer.MAX_VALUE);
        checkCancelled.run();
        return new LayoutLexing(List.copyOf(lexer.layoutTokens), lexer.openLiteralAtEnd);
    }

    /** Lex a suffix beginning at a known default-state token boundary. */
    public static LayoutLexing layoutTokensFrom(
            String source, int offset, Runnable checkCancelled) {
        return layoutTokensUntil(source, offset, checkCancelled, token -> false);
    }

    public static LayoutLexing layoutTokensUntil(
            String source,
            int offset,
            Runnable checkCancelled,
            Predicate<LayoutToken> stopAfterToken) {
        if (offset < 0
                || offset > source.length()
                || (offset > 0
                        && offset < source.length()
                        && Character.isHighSurrogate(source.charAt(offset - 1))
                        && Character.isLowSurrogate(source.charAt(offset)))) {
            throw new IllegalArgumentException("Invalid UTF-16 boundary");
        }
        checkCancelled.run();
        var lexer =
                new PbsLexer(source, FileId.none(), DiagnosticSink.empty(), checkCancelled, true);
        lexer.stopAfterToken = stopAfterToken;
        lexer.current = offset;
        lexer.lexInternal(Integer.MAX_VALUE);
        checkCancelled.run();
        return new LayoutLexing(List.copyOf(lexer.layoutTokens), lexer.openLiteralAtEnd);
    }

    public static boolean isKeyword(final String text) {
        return text != null && KEYWORDS.containsKey(text);
    }

    public static boolean isIdentifierLexeme(final String text) {
        if (text == null || text.isEmpty() || isKeyword(text)) {
            return false;
        }
        int index = 0;
        final int first = text.codePointAt(0);
        if (!(first == '_' || Character.isAlphabetic(first))) {
            return false;
        }
        index += Character.charCount(first);
        while (index < text.length()) {
            final int codePoint = text.codePointAt(index);
            if (!(codePoint == '_'
                    || Character.isAlphabetic(codePoint)
                    || Character.isDigit(codePoint))) {
                return false;
            }
            index += Character.charCount(codePoint);
        }
        return true;
    }

    private ReadOnlyList<PbsToken> lexInternal(int limit) {
        while (tokens.size() < limit && (!isAtEnd() || state != LexerState.DEFAULT)) {
            switch (state) {
                case DEFAULT -> scanDefaultState();
                case IDENTIFIER -> scanIdentifierState();
                case NUMBER -> scanNumberState();
                case STRING -> scanStringState();
                case DOC_TEXT_BLOCK -> scanDocTextBlockState();
                case LINE_COMMENT -> scanLineCommentState();
            }
            if (state == LexerState.DEFAULT
                    && stopAfterToken != null
                    && !layoutTokens.isEmpty()
                    && layoutTokens.getLast().end() == current
                    && stopAfterToken.test(layoutTokens.getLast())) break;
        }
        tokens.add(new PbsToken(PbsTokenKind.EOF, "", currentByte, currentByte));
        return ReadOnlyList.wrap(tokens);
    }

    private void scanDefaultState() {
        if (isAtEnd()) {
            return;
        }
        start = current;
        startByte = currentByte;
        final int c = advance();
        if (start == 0 && c == 0xfeff) return;
        switch (c) {
            case ' ', '\r', '\t', '\n' -> {
                // Deliberately ignored.
            }
            case '(' -> addToken(PbsTokenKind.LEFT_PAREN);
            case ')' -> addToken(PbsTokenKind.RIGHT_PAREN);
            case '{' -> addToken(PbsTokenKind.LEFT_BRACE);
            case '}' -> addToken(PbsTokenKind.RIGHT_BRACE);
            case '[' -> addToken(PbsTokenKind.LEFT_BRACKET);
            case ']' -> addToken(PbsTokenKind.RIGHT_BRACKET);
            case ',' -> addToken(PbsTokenKind.COMMA);
            case ':' -> addToken(PbsTokenKind.COLON);
            case ';' -> addToken(PbsTokenKind.SEMICOLON);
            case '@' -> {
                if (match('@')) scanAssetRoute();
                else addToken(PbsTokenKind.AT);
            }
            case '?' -> addToken(PbsTokenKind.QUESTION);
            case '+' -> addToken(match('=') ? PbsTokenKind.PLUS_EQUAL : PbsTokenKind.PLUS);
            case '-' -> {
                if (match('>')) {
                    addToken(PbsTokenKind.ARROW);
                    return;
                }
                addToken(match('=') ? PbsTokenKind.MINUS_EQUAL : PbsTokenKind.MINUS);
            }
            case '*' -> addToken(match('=') ? PbsTokenKind.STAR_EQUAL : PbsTokenKind.STAR);
            case '%' -> addToken(match('=') ? PbsTokenKind.PERCENT_EQUAL : PbsTokenKind.PERCENT);
            case '.' -> {
                if (match('.')) {
                    addToken(PbsTokenKind.DOT_DOT);
                    return;
                }
                addToken(PbsTokenKind.DOT);
            }
            case '!' -> addToken(match('=') ? PbsTokenKind.BANG_EQUAL : PbsTokenKind.BANG);
            case '=' -> addToken(match('=') ? PbsTokenKind.EQUAL_EQUAL : PbsTokenKind.EQUAL);
            case '<' -> addToken(match('=') ? PbsTokenKind.LESS_EQUAL : PbsTokenKind.LESS);
            case '>' -> addToken(match('=') ? PbsTokenKind.GREATER_EQUAL : PbsTokenKind.GREATER);
            case '&' -> {
                if (match('&')) {
                    addToken(PbsTokenKind.AND_AND);
                    return;
                }
                report(LexErrors.E_LEX_INVALID_CHAR, "Unexpected '&'");
            }
            case '|' -> {
                if (match('|')) {
                    addToken(PbsTokenKind.OR_OR);
                    return;
                }
                report(LexErrors.E_LEX_INVALID_CHAR, "Unexpected '|'");
            }
            case '/' -> {
                if (match('/')) {
                    state = LexerState.LINE_COMMENT;
                    return;
                }
                addToken(match('=') ? PbsTokenKind.SLASH_EQUAL : PbsTokenKind.SLASH);
            }
            case '"' -> {
                if (peek() == '"' && peekNext() == '"') {
                    advance();
                    advance();
                    state = LexerState.DOC_TEXT_BLOCK;
                    return;
                }
                state = LexerState.STRING;
            }
            default -> {
                if (isDigit(c)) {
                    state = LexerState.NUMBER;
                    return;
                }
                if (isIdentifierStart(c)) {
                    state = LexerState.IDENTIFIER;
                    return;
                }
                report(
                        LexErrors.E_LEX_INVALID_CHAR,
                        "Invalid character: '%s'".formatted(Character.toString(c)));
            }
        }
    }

    private static boolean routeCharacter(int c) {
        return c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '_';
    }

    private void scanRouteSegment() {
        while (routeCharacter(peek()) || peek() == '-' && routeCharacter(peekNext())) advance();
    }

    private void scanAssetRoute() {
        if (!source.startsWith("assets.", current)) {
            report(LexErrors.E_LEX_INVALID_ASSET_ROUTE, "Expected @@assets.<bank>");
            return;
        }
        for (int i = 0; i < "assets".length(); i++) advance();
        do {
            advance();
            if (!routeCharacter(peek())) {
                report(LexErrors.E_LEX_INVALID_ASSET_ROUTE, "Expected a bank path segment");
                return;
            }
            scanRouteSegment();
        } while (peek() == '.' && peekNext() != '.');

        // A slash introduces a member only when followed by a kind and a colon.
        if (peek() == '/') {
            int colon = current + 1;
            while (colon < source.length() && routeCharacter(source.charAt(colon))) colon++;
            if (colon > current + 1 && colon < source.length() && source.charAt(colon) == ':') {
                while (current <= colon) advance();
                if (!routeCharacter(peek())) {
                    report(
                            LexErrors.E_LEX_INVALID_ASSET_ROUTE,
                            "Expected a public member name after ':'");
                    return;
                }
                scanRouteSegment();
            }
        }
        addToken(PbsTokenKind.ASSET_ROUTE);
    }

    private void scanIdentifierState() {
        while (!isAtEnd() && isIdentifierPart(peek())) {
            advance();
        }

        final String text = source.substring(start, current);
        final PbsTokenKind kind = KEYWORDS.getOrDefault(text, PbsTokenKind.IDENTIFIER);
        addToken(kind);
        state = LexerState.DEFAULT;
    }

    private void scanNumberState() {
        while (!isAtEnd() && isDigit(peek())) {
            advance();
        }

        var isFloat = false;
        if (!isAtEnd() && peek() == '.' && peekNext() != '.') {
            isFloat = true;
            advance();
            while (!isAtEnd() && isDigit(peek())) {
                advance();
            }
        }

        if (!isFloat && !isAtEnd() && peek() == 'b') {
            advance();
            addToken(PbsTokenKind.BOUNDED_LITERAL);
            state = LexerState.DEFAULT;
            return;
        }

        addToken(isFloat ? PbsTokenKind.FLOAT_LITERAL : PbsTokenKind.INT_LITERAL);
        state = LexerState.DEFAULT;
    }

    private void scanStringState() {
        while (!isAtEnd() && peek() != '"') {
            if (peek() == '\\') {
                final var escapeStart = currentByte;
                advance();
                if (!isAtEnd()) {
                    final var escaped = advance();
                    if (!isValidStringEscape(escaped)) {
                        report(
                                LexErrors.E_LEX_INVALID_STRING_ESCAPE,
                                "Invalid string escape '\\%s'"
                                        .formatted(Character.toString(escaped)),
                                escapeStart,
                                currentByte);
                    }
                }
                continue;
            }
            advance();
        }

        if (isAtEnd()) {
            addOpenLiteralForLayout(PbsTokenKind.STRING_LITERAL);
            report(LexErrors.E_LEX_UNTERMINATED_STRING, "Unterminated string literal");
            state = LexerState.DEFAULT;
            return;
        }

        // Closing quote.
        advance();
        addToken(PbsTokenKind.STRING_LITERAL);
        state = LexerState.DEFAULT;
    }

    private void scanDocTextBlockState() {
        while (!isAtEnd()) {
            if (peek() == '"' && peekNext() == '"' && peekAfterNext() == '"') {
                advance();
                advance();
                advance();
                addToken(PbsTokenKind.DOC_TEXT_BLOCK);
                state = LexerState.DEFAULT;
                return;
            }
            advance();
        }

        addOpenLiteralForLayout(PbsTokenKind.DOC_TEXT_BLOCK);
        report(
                LexErrors.E_LEX_UNTERMINATED_DOC_TEXT_BLOCK,
                "Unterminated documentation text block");
        state = LexerState.DEFAULT;
    }

    private void scanLineCommentState() {
        while (!isAtEnd() && peek() != '\n') {
            advance();
        }
        addToken(PbsTokenKind.COMMENT);
        state = LexerState.DEFAULT;
    }

    private void addOpenLiteralForLayout(PbsTokenKind kind) {
        if (layoutTokens != null) {
            openLiteralAtEnd = true;
            addToken(kind);
        }
    }

    private void addToken(final PbsTokenKind kind) {
        if (layoutTokens != null) {
            layoutTokens.add(new LayoutToken(kind, start, current));
            return;
        }
        final String lexeme = source.substring(start, current);
        tokens.add(new PbsToken(kind, lexeme, startByte, currentByte));
    }

    private boolean match(final char expected) {
        if (isAtEnd()) return false;
        final var codePoint = source.codePointAt(current);
        if (Character.charCount(codePoint) != 1 || codePoint != expected) {
            return false;
        }
        current++;
        currentByte++;
        return true;
    }

    private int advance() {
        if (current >= nextCancellationCheck) {
            checkCancelled.run();
            nextCancellationCheck = current + 4096;
        }
        final int codePoint = source.codePointAt(current);
        current += Character.charCount(codePoint);
        currentByte += utf8Bytes(codePoint);
        return codePoint;
    }

    private int peek() {
        if (isAtEnd()) return '\0';
        return source.codePointAt(current);
    }

    private int peekNext() {
        if (isAtEnd()) return '\0';
        final int first = source.codePointAt(current);
        final int nextIndex = current + Character.charCount(first);
        if (nextIndex >= source.length()) return '\0';
        return source.codePointAt(nextIndex);
    }

    private int peekAfterNext() {
        if (isAtEnd()) return '\0';
        final int first = source.codePointAt(current);
        final int secondIndex = current + Character.charCount(first);
        if (secondIndex >= source.length()) return '\0';
        final int second = source.codePointAt(secondIndex);
        final int thirdIndex = secondIndex + Character.charCount(second);
        if (thirdIndex >= source.length()) return '\0';
        return source.codePointAt(thirdIndex);
    }

    private boolean isAtEnd() {
        return current >= source.length();
    }

    private boolean isDigit(final int c) {
        return c >= '0' && c <= '9';
    }

    private boolean isIdentifierStart(final int c) {
        return c == '_' || Character.isAlphabetic(c);
    }

    public static boolean isIdentifierPart(final int c) {
        return c == '_' || Character.isAlphabetic(c) || Character.isDigit(c);
    }

    private boolean isValidStringEscape(final int escaped) {
        return escaped == '\\'
                || escaped == '"'
                || escaped == 'n'
                || escaped == 'r'
                || escaped == 't';
    }

    private void report(final LexErrors lexErrors, final String message) {
        report(lexErrors, message, startByte, currentByte);
    }

    private void report(
            final LexErrors lexErrors,
            final String message,
            final int spanStart,
            final int spanEnd) {
        if (layoutTokens != null) return;
        Diagnostics.error(
                diagnostics, lexErrors.name(), message, new Span(fileId, spanStart, spanEnd));
    }

    private int utf8Bytes(final int codePoint) {
        if (codePoint <= 0x7F) {
            return 1;
        }
        if (codePoint <= 0x7FF) {
            return 2;
        }
        if (codePoint <= 0xFFFF) {
            return 3;
        }
        return 4;
    }

    private static Map<String, PbsTokenKind> buildKeywords() {
        final var map = new HashMap<String, PbsTokenKind>();
        map.put("import", PbsTokenKind.IMPORT);
        map.put("from", PbsTokenKind.FROM);
        map.put("as", PbsTokenKind.AS);

        map.put("service", PbsTokenKind.SERVICE);
        map.put("host", PbsTokenKind.HOST);
        map.put("fn", PbsTokenKind.FN);
        map.put("apply", PbsTokenKind.APPLY);
        map.put("bind", PbsTokenKind.BIND);
        map.put("new", PbsTokenKind.NEW);
        map.put("implements", PbsTokenKind.IMPLEMENTS);
        map.put("using", PbsTokenKind.USING);
        map.put("ctor", PbsTokenKind.CTOR);
        map.put("let", PbsTokenKind.LET);
        map.put("const", PbsTokenKind.CONST);
        map.put("global", PbsTokenKind.GLOBAL);
        map.put("declare", PbsTokenKind.DECLARE);
        map.put("struct", PbsTokenKind.STRUCT);
        map.put("contract", PbsTokenKind.CONTRACT);
        map.put("error", PbsTokenKind.ERROR);
        map.put("enum", PbsTokenKind.ENUM);
        map.put("callback", PbsTokenKind.CALLBACK);
        map.put("builtin", PbsTokenKind.BUILTIN);
        map.put("Self", PbsTokenKind.SELF);
        map.put("this", PbsTokenKind.THIS);
        map.put("pub", PbsTokenKind.PUB);
        map.put("mut", PbsTokenKind.MUT);
        map.put("mod", PbsTokenKind.MOD);
        map.put("type", PbsTokenKind.TYPE);

        map.put("if", PbsTokenKind.IF);
        map.put("else", PbsTokenKind.ELSE);
        map.put("switch", PbsTokenKind.SWITCH);
        map.put("default", PbsTokenKind.DEFAULT);
        map.put("for", PbsTokenKind.FOR);
        map.put("iterate", PbsTokenKind.ITERATE);
        map.put("until", PbsTokenKind.UNTIL);
        map.put("step", PbsTokenKind.STEP);
        map.put("while", PbsTokenKind.WHILE);
        map.put("break", PbsTokenKind.BREAK);
        map.put("continue", PbsTokenKind.CONTINUE);
        map.put("return", PbsTokenKind.RETURN);
        map.put("void", PbsTokenKind.VOID);
        map.put("optional", PbsTokenKind.OPTIONAL);
        map.put("result", PbsTokenKind.RESULT);
        map.put("some", PbsTokenKind.SOME);
        map.put("none", PbsTokenKind.NONE);
        map.put("ok", PbsTokenKind.OK);
        map.put("err", PbsTokenKind.ERR);
        map.put("handle", PbsTokenKind.HANDLE);

        map.put("true", PbsTokenKind.TRUE);
        map.put("false", PbsTokenKind.FALSE);
        map.put("and", PbsTokenKind.AND);
        map.put("or", PbsTokenKind.OR);
        map.put("not", PbsTokenKind.NOT);

        map.put("spawn", PbsTokenKind.SPAWN);
        map.put("yield", PbsTokenKind.YIELD);
        map.put("sleep", PbsTokenKind.SLEEP);
        map.put("match", PbsTokenKind.MATCH);
        return map;
    }
}
