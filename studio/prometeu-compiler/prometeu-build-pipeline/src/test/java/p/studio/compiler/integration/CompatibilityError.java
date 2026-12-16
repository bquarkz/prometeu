package p.studio.compiler.integration;

enum CompatibilityError {
    NONE,
    RAW_SYSCALL_IN_PRELOAD,
    HOSTCALL_INDEX_OUT_OF_BOUNDS,
    UNUSED_SYSC_DECL,
    MISSING_CAPABILITY,
    RUNTIME_BACKED_REQUIRED,
    RUNTIME_REJECTED,
}
