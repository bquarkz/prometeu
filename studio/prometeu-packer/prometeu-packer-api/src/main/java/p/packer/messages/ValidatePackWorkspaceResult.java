package p.packer.messages;

import java.util.List;
import java.util.Objects;
import p.packer.dtos.PackerPackValidationAssetDTO;

public record ValidatePackWorkspaceResult(
        PackerOperationStatus status, String summary, List<PackerPackValidationAssetDTO> assets) {

    public ValidatePackWorkspaceResult {
        Objects.requireNonNull(status, "status");
        summary = Objects.requireNonNull(summary, "summary").trim();
        assets = List.copyOf(Objects.requireNonNull(assets, "assets"));
        if (summary.isBlank()) {
            throw new IllegalArgumentException("summary must not be blank");
        }
    }

    public boolean canPack() {
        return assets.isEmpty();
    }
}
