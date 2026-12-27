package p.studio.api.execution;

import java.util.Objects;
import p.studio.api.project.ProjectLocalStudioState.CodeBreakpoint;

/** Host-confirmed or explicitly pending state of one intent in one Play generation. */
public record DebugBreakpointBinding(
        CodeBreakpoint intent, String runId, String programSha256, Status status, Long pc) {
    public enum Status {
        CONFIRMED,
        HIT,
        UPDATING,
        DISABLED,
        SOURCE_UNAVAILABLE,
        SOURCE_NOT_CONSUMED,
        SOURCE_AMBIGUOUS,
        SOURCE_CHANGED,
        NO_SYMBOLS,
        NO_CODE,
        AMBIGUOUS,
        INVALID_SYMBOLS
    }

    public DebugBreakpointBinding {
        Objects.requireNonNull(intent);
        Objects.requireNonNull(runId);
        Objects.requireNonNull(programSha256);
        Objects.requireNonNull(status);
        if (((status == Status.CONFIRMED || status == Status.HIT) && pc == null)
                || (status != Status.CONFIRMED
                        && status != Status.HIT
                        && status != Status.UPDATING
                        && pc != null)
                || (pc != null && pc < 0))
            throw new IllegalArgumentException("Invalid breakpoint confirmation");
    }
}
