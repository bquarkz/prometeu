package p.packer.messages;

import java.util.Objects;
import p.packer.dtos.PackerPackSummaryDTO;

public record PackWorkspaceSummaryResult(
        PackerOperationStatus status, String summary, PackerPackSummaryDTO packSummary) {

    public PackWorkspaceSummaryResult {
        Objects.requireNonNull(status, "status");
        summary = Objects.requireNonNull(summary, "summary").trim();
        Objects.requireNonNull(packSummary, "packSummary");
        if (summary.isBlank()) {
            throw new IllegalArgumentException("summary must not be blank");
        }
    }
}
