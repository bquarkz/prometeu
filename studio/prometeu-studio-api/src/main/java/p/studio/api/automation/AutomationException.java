package p.studio.api.automation;

import java.util.Objects;

/** Expected service failure, independent of the transport used by an automation client. */
public final class AutomationException extends IllegalStateException {
    private final AutomationFailure failure;

    public AutomationException(AutomationFailure.Code code, String message) {
        this(new AutomationFailure(Objects.requireNonNull(code), message));
    }

    public AutomationException(AutomationFailure failure) {
        super(Objects.requireNonNull(failure).message());
        this.failure = failure;
    }

    public AutomationFailure failure() {
        return failure;
    }
}
