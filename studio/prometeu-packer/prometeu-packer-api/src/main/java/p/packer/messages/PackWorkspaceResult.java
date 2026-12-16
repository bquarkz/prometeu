package p.packer.messages;

import p.packer.dtos.PackerPackExecutionSummaryDTO;

import java.util.Objects;

public record PackWorkspaceResult(
        PackerOperationStatus status,
        String summary,
        PackerPackExecutionSummaryDTO result, java.util.List<p.packer.dtos.PackerDiagnosticDTO> diagnostics) {

    public PackWorkspaceResult(PackerOperationStatus status,String summary,PackerPackExecutionSummaryDTO result){this(status,summary,result,java.util.List.of());}

    public PackWorkspaceResult {
        Objects.requireNonNull(status, "status");
        diagnostics=java.util.List.copyOf(diagnostics);
        summary = Objects.requireNonNull(summary, "summary").trim();
        Objects.requireNonNull(result, "result");
        if (summary.isBlank()) {
            throw new IllegalArgumentException("summary must not be blank");
        }
    }
}
