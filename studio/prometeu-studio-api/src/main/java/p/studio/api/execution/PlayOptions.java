package p.studio.api.execution;

/** Explicit per-session save and debugging choices. */
public record PlayOptions(boolean disposableSave, boolean debug,
                          java.util.List<p.studio.api.project.ProjectLocalStudioState.CodeBreakpoint> breakpoints) {
    public PlayOptions(boolean disposableSave) { this(disposableSave, false, java.util.List.of()); }
    public PlayOptions(boolean disposableSave, boolean debug) { this(disposableSave, debug, java.util.List.of()); }
    public PlayOptions {
        breakpoints = java.util.List.copyOf(java.util.Objects.requireNonNull(breakpoints));
        if (breakpoints.size() > 4096) throw new IllegalArgumentException("Too many breakpoints");
    }
    public static final PlayOptions PERSISTENT = new PlayOptions(false);
}
