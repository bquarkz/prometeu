package p.packer.messages;

import java.util.List;
import java.util.Objects;
import p.packer.dtos.PackerDiagnosticDTO;
import p.packer.dtos.PackerPackExecutionSummaryDTO;

public record PackWorkspaceResult(
        PackerOperationStatus status,
        String summary,
        PackerPackExecutionSummaryDTO result,
        List<PackerDiagnosticDTO> diagnostics) {

    public PackWorkspaceResult(
            PackerOperationStatus status, String summary, PackerPackExecutionSummaryDTO result) {
        this(status, summary, result, List.of());
    }

    public PackWorkspaceResult {
        Objects.requireNonNull(status, "status");
        diagnostics = List.copyOf(diagnostics);
        summary = Objects.requireNonNull(summary, "summary").trim();
        Objects.requireNonNull(result, "result");
        if (summary.isBlank()) {
            throw new IllegalArgumentException("summary must not be blank");
        }
    }
}
