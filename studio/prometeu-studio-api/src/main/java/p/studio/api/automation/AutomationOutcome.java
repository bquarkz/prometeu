package p.studio.api.automation;

import java.util.List;
import java.util.Map;
import p.studio.api.values.ValueMaps;

public record AutomationOutcome(
        Kind kind,
        long requestedFrames,
        long completedFrames,
        List<String> diagnostics,
        CanonicalCapture capture,
        Map<String, Object> diagnosticResult,
        RuntimeObservation observation) {
    public AutomationOutcome(
            Kind kind,
            long requestedFrames,
            long completedFrames,
            List<String> diagnostics,
            CanonicalCapture capture,
            Map<String, Object> diagnosticResult) {
        this(kind, requestedFrames, completedFrames, diagnostics, capture, diagnosticResult, null);
    }

    public AutomationOutcome(
            Kind kind,
            long requestedFrames,
            long completedFrames,
            List<String> diagnostics,
            CanonicalCapture capture) {
        this(kind, requestedFrames, completedFrames, diagnostics, capture, Map.of());
    }

    public enum Kind {
        SUCCEEDED,
        TERMINATED,
        GUEST_FAULT,
        INFRASTRUCTURE_FAILURE,
        CANCELLED,
        ACTION_REQUIRED
    }

    public AutomationOutcome {
        diagnostics = List.copyOf(diagnostics);
        diagnosticResult = ValueMaps.object(diagnosticResult);
    }
}
