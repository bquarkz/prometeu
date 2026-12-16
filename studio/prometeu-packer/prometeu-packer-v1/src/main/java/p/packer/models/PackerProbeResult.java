package p.packer.models;

import java.util.List;
import java.util.Map;

public record PackerProbeResult(
        PackerFileProbe fileProbe,
        Map<String, Object> metadata,
        List<PackerDiagnostic> diagnostics) {
}