package p.studio.api.assets;

import java.nio.file.Path;
import java.util.Map;
import p.studio.api.values.ValueMaps;

public record AssetDiagnostic(
        String severity,
        String category,
        String message,
        Path evidencePath,
        boolean blocking,
        String producer,
        String code,
        Map<String, Object> context) {
    public AssetDiagnostic(
            String severity, String category, String message, Path evidencePath, boolean blocking) {
        this(severity, category, message, evidencePath, blocking, "packer", null, Map.of());
    }

    public AssetDiagnostic {
        context = ValueMaps.object(context);
    }
}
