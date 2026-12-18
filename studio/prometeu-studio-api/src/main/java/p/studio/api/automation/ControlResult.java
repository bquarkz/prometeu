package p.studio.api.automation;

public record ControlResult(
        Status status, TaskIdentity task, String diagnostic, ControlObservation observation) {
    public ControlResult(Status status, TaskIdentity task, String diagnostic) {
        this(status, task, diagnostic, null);
    }

    public ControlResult withObservation(ControlObservation value) {
        return new ControlResult(status, task, diagnostic, value);
    }

    public enum Status {
        GRANTED,
        ACQUIRED,
        RETURNED,
        BUSY,
        DIRTY_DOCUMENTS,
        SAVE_FAILED,
        CONNECTION_FAILED,
        CONNECTION_CONFLICT,
        NOT_GRANTED,
        INVALID_TASK,
        CLOSED,
        CLEANUP_FAILED
    }

    public boolean success() {
        return status == Status.GRANTED || status == Status.ACQUIRED || status == Status.RETURNED;
    }

    public static ControlResult of(Status status, String message) {
        return new ControlResult(status, null, message);
    }
}
