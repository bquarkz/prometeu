package p.studio.core.shipper;

import java.util.List;
import java.util.Map;
import p.studio.api.diagnostic.StudioDiagnostic;
import p.studio.api.values.ValueMaps;

/** Application-adapted compiler rejection; Core never imports compiler exception classes. */
public final class CompilerBuildFailure extends RuntimeException {
    private final List<StudioDiagnostic> issues;
    private final Map<String, Object> context;
    private final boolean payloadAvailable;

    public CompilerBuildFailure(
            String message,
            List<StudioDiagnostic> issues,
            Map<String, Object> context,
            boolean payloadAvailable) {
        super(message);
        this.issues = List.copyOf(issues);
        this.context = ValueMaps.object(context);
        this.payloadAvailable = payloadAvailable;
    }

    public List<StudioDiagnostic> issues() {
        return issues;
    }

    public Map<String, Object> context() {
        return context;
    }

    public boolean payloadAvailable() {
        return payloadAvailable;
    }
}
