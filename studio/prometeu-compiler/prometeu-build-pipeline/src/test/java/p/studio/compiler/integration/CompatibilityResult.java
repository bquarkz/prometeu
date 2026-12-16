package p.studio.compiler.integration;

record CompatibilityResult(
        CompatibilityError error,
        int hostcallCount,
        String runtimeLine,
        String adapterMode,
        String reason) {

    CompatibilityResult {
        reason = reason == null ? "" : reason;
    }
}
