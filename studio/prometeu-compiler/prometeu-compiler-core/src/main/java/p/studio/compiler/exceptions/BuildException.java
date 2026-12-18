package p.studio.compiler.exceptions;

import java.util.List;
import java.util.Map;
import p.studio.compiler.messages.BuildingIssue;
import p.studio.compiler.source.diagnostics.SourceReference;

public class BuildException extends RuntimeException {
    private final boolean diagnosticPayloadAvailable;
    private final List<BuildingIssue> diagnostics;
    private final String failedStage;
    private final Map<Integer, SourceReference> sourceReferences;

    public BuildException(String message) {
        this(message, null);
    }

    public BuildException(String message, Throwable cause) {
        super(message, cause);
        diagnosticPayloadAvailable = false;
        diagnostics = List.of();
        failedStage = null;
        sourceReferences = Map.of();
    }

    public BuildException(
            String message,
            Throwable cause,
            List<BuildingIssue> diagnostics,
            String failedStage,
            Map<Integer, SourceReference> sourceReferences) {
        super(message, cause);
        this.diagnosticPayloadAvailable = true;
        this.diagnostics = List.copyOf(diagnostics);
        this.failedStage = failedStage;
        this.sourceReferences = Map.copyOf(sourceReferences);
    }

    public boolean hasDiagnosticPayload() {
        return diagnosticPayloadAvailable;
    }

    public List<BuildingIssue> getDiagnostics() {
        return diagnostics;
    }

    public String getFailedStage() {
        return failedStage;
    }

    public Map<Integer, SourceReference> getSourceReferences() {
        return sourceReferences;
    }
}
