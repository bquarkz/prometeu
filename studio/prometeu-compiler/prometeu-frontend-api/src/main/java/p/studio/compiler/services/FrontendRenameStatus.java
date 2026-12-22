package p.studio.compiler.services;

public enum FrontendRenameStatus {
    COMPLETE,
    CHOICE_REQUIRED,
    NO_SYMBOL,
    INVALID_NAME,
    CONFLICT,
    INCOMPLETE,
    READ_ONLY,
    UNAVAILABLE,
    CANCELLED,
    FAILED
}
