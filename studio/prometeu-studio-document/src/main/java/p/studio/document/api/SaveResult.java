package p.studio.document.api;

public enum SaveResult {
    SAVED,
    CLEAN,
    CONVERSION_REQUIRED,
    CONFLICT,
    UNAVAILABLE,
    UNCERTAIN,
    FAILED,
    READ_ONLY
}
