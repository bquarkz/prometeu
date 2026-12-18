package p.studio.api.assets;

import java.nio.file.Path;
import java.util.Map;
import p.studio.api.values.ValueMaps;

public record AssetPackDiagnostic(
        String severity,
        String message,
        boolean blocking,
        String producer,
        String code,
        Path evidencePath,
        Map<String, Object> context) {
    public AssetPackDiagnostic(String severity, String message, boolean blocking) {
        this(severity, message, blocking, "packer", null, null, Map.of());
    }

    public AssetPackDiagnostic {
        context = ValueMaps.object(context);
    }
}
