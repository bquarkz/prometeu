package p.studio.api.assets;

import java.nio.file.Path;

public record AssetEmittedArtifact(String label, Path path, boolean canonical, long sizeBytes) {
}
