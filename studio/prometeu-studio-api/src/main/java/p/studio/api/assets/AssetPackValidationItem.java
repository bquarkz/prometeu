package p.studio.api.assets;

import java.nio.file.Path;
import java.util.List;

public record AssetPackValidationItem(
        int assetId,
        String assetName,
        Path assetPath,
        long lastModified,
        List<AssetPackDiagnostic> diagnostics) {
    public AssetPackValidationItem {
        diagnostics = List.copyOf(diagnostics);
    }

    public boolean blocked() {
        return diagnostics.stream().anyMatch(AssetPackDiagnostic::blocking);
    }
}
