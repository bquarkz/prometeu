package p.studio.api.execution;

import java.util.List;
import java.util.Objects;
import p.studio.api.project.ProjectLocalStudioState.CodeBreakpoint;

/** Explicit per-session save and debugging choices. */
public record PlayOptions(boolean disposableSave, boolean debug, List<CodeBreakpoint> breakpoints) {
    public PlayOptions(boolean disposableSave) {
        this(disposableSave, false, List.of());
    }

    public PlayOptions(boolean disposableSave, boolean debug) {
        this(disposableSave, debug, List.of());
    }

    public PlayOptions {
        breakpoints = List.copyOf(Objects.requireNonNull(breakpoints));
        if (breakpoints.size() > 4096) throw new IllegalArgumentException("Too many breakpoints");
    }

    public static final PlayOptions PERSISTENT = new PlayOptions(false);
}
