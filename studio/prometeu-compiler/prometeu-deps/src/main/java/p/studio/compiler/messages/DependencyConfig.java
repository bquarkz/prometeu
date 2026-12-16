package p.studio.compiler.messages;

import java.nio.file.Path;

public record DependencyConfig(
        boolean explain,
        Path cacheDir,
        String buildTargetId) {
    public DependencyConfig(boolean explain, Path cacheDir) { this(explain, cacheDir, "production"); }
    public DependencyConfig {
        buildTargetId = buildTargetId == null ? "production" : buildTargetId;
        if (!buildTargetId.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}")) throw new IllegalArgumentException("Invalid build target ID");
    }
}
