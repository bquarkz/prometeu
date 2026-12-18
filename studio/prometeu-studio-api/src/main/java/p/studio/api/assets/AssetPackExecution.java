package p.studio.api.assets;

import java.util.List;

public record AssetPackExecution(
        AssetOperationStatus status,
        String summary,
        String canonicalArtifactName,
        int packedAssetCount,
        long elapsedMillis,
        List<AssetEmittedArtifact> emittedArtifacts,
        List<AssetPackDiagnostic> diagnostics) {
    public AssetPackExecution(
            AssetOperationStatus status,
            String summary,
            String name,
            int count,
            long elapsed,
            List<AssetEmittedArtifact> emitted) {
        this(status, summary, name, count, elapsed, emitted, List.of());
    }

    public AssetPackExecution {
        emittedArtifacts = List.copyOf(emittedArtifacts);
        diagnostics = List.copyOf(diagnostics);
    }
}
