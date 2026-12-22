package p.studio.api.session;

public enum SemanticRenameStatus {
    READY,
    NO_SYMBOL,
    INVALID_NAME,
    CONFLICT,
    INCOMPLETE,
    READ_ONLY,
    STALE,
    UNAVAILABLE,
    CANCELLED,
    FAILED
}
