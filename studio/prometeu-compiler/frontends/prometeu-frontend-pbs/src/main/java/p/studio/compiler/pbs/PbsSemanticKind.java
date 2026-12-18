package p.studio.compiler.pbs;

import java.util.Arrays;
import java.util.List;
import p.studio.compiler.pbs.lexer.PbsToken;

public enum PbsSemanticKind {
    COMMENT("pbs-comment"),
    STRING("pbs-string"),
    NUMBER("pbs-number"),
    LITERAL("pbs-literal"),
    LIFECYCLE("pbs-lifecycle"),
    KEYWORD("pbs-keyword"),
    OPERATOR("pbs-operator"),
    PUNCTUATION("pbs-punctuation"),
    FUNCTION("pbs-function"),
    METHOD("pbs-method"),
    CONSTRUCTOR("pbs-constructor"),
    STRUCT("pbs-struct"),
    CONTRACT("pbs-contract"),
    HOST("pbs-host"),
    BUILTIN_TYPE("pbs-builtin-type"),
    SERVICE("pbs-service"),
    ASSET("pbs-asset"),
    ERROR("pbs-error"),
    ENUM("pbs-enum"),
    CALLBACK("pbs-callback"),
    GLOBAL("pbs-global"),
    CONST("pbs-const"),
    IMPLEMENTS("pbs-implements"),
    IDENTIFIER("pbs-identifier"),
    LOCAL("pbs-local"),
    PARAMETER("pbs-parameter"),
    FIELD("pbs-field"),
    ATTRIBUTE("pbs-attribute"),
    ATTRIBUTE_ARGUMENT("pbs-attribute-argument"),
    MODULE("pbs-module");

    private final String semanticKey;

    PbsSemanticKind(final String semanticKey) {
        this.semanticKey = semanticKey;
    }

    public String semanticKey() {
        return semanticKey;
    }

    public static List<String> semanticKeys() {
        return Arrays.stream(values()).map(PbsSemanticKind::semanticKey).toList();
    }

    public static PbsSemanticKind forToken(final PbsToken token) {
        return switch (token.kind()) {
            case ASSET_ROUTE -> ASSET;
            case COMMENT -> COMMENT;
            case STRING_LITERAL, DOC_TEXT_BLOCK -> STRING;
            case INT_LITERAL, FLOAT_LITERAL, BOUNDED_LITERAL -> NUMBER;
            case TRUE, FALSE, NONE, SOME, OK, ERR -> LITERAL;
            case VOID, OPTIONAL, RESULT -> BUILTIN_TYPE;
            case IMPLEMENTS -> IMPLEMENTS;
            case IMPORT,
                    FROM,
                    AS,
                    SERVICE,
                    HOST,
                    FN,
                    APPLY,
                    BIND,
                    NEW,
                    USING,
                    CTOR,
                    DECLARE,
                    LET,
                    CONST,
                    GLOBAL,
                    STRUCT,
                    CONTRACT,
                    ERROR,
                    ENUM,
                    CALLBACK,
                    BUILTIN,
                    SELF,
                    THIS,
                    PUB,
                    MUT,
                    MOD,
                    TYPE,
                    IF,
                    ELSE,
                    SWITCH,
                    DEFAULT,
                    FOR,
                    ITERATE,
                    UNTIL,
                    STEP,
                    WHILE,
                    BREAK,
                    CONTINUE,
                    RETURN,
                    HANDLE,
                    AND,
                    OR,
                    NOT,
                    SPAWN,
                    YIELD,
                    SLEEP,
                    MATCH ->
                    KEYWORD;
            case PLUS,
                    MINUS,
                    STAR,
                    SLASH,
                    PERCENT,
                    BANG,
                    PLUS_EQUAL,
                    MINUS_EQUAL,
                    STAR_EQUAL,
                    SLASH_EQUAL,
                    PERCENT_EQUAL,
                    BANG_EQUAL,
                    EQUAL,
                    EQUAL_EQUAL,
                    LESS,
                    LESS_EQUAL,
                    GREATER,
                    GREATER_EQUAL,
                    AND_AND,
                    OR_OR,
                    ARROW,
                    QUESTION ->
                    OPERATOR;
            case LEFT_PAREN,
                    RIGHT_PAREN,
                    LEFT_BRACE,
                    RIGHT_BRACE,
                    LEFT_BRACKET,
                    RIGHT_BRACKET,
                    COMMA,
                    COLON,
                    SEMICOLON,
                    AT,
                    DOT,
                    DOT_DOT ->
                    PUNCTUATION;
            case IDENTIFIER, EOF -> null;
        };
    }
}
