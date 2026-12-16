package p.studio.api.automation;

import java.util.Objects;

/** Current authority and cleanup are independent of an operation's success or failure. */
public record ControlObservation(ControlState state, Cleanup cleanup, boolean taskRevoked,
        boolean closed, AutomationFailure failure) {
    public enum Cleanup { NOT_REQUIRED, PENDING, COMPLETED, FAILED }
    public ControlObservation { Objects.requireNonNull(state); Objects.requireNonNull(cleanup); }
    public java.util.Map<String, Object> toMap() {
        return p.studio.api.values.ValueMaps.fields("state", state.name(), "cleanup", cleanup.name(),
                "taskRevoked", taskRevoked, "closed", closed, "failure", failure == null ? null
                        : p.studio.api.values.ValueMaps.fields("code", failure.code().name(), "message", failure.message(),
                        "runtimeError", failure.runtimeError(), "details", failure.details(),
                        "observation", failure.observation() == null ? null : failure.observation().toMap()));
    }
}
