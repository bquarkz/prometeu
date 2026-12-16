package p.studio.api.execution;

public enum ExecutionState {
    IDLE,
    PREPARING,
    PREPARE_FAILED,
    CONNECTING,
    RUNNING,
    PAUSING,
    PAUSED,
    RESUMING,
    STOPPING,
    RUNTIME_FAILED,
    STOPPED
}
