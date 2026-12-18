package p.studio.compiler.models;

import java.nio.file.Path;
import java.util.List;
import p.studio.compiler.messages.BuildingIssue;

public record BuildResult(
        CompileResult compileResult, List<BuildingIssue> diagnostics, Path bytecodeArtifactPath) {
    public BuildResult {
        diagnostics = List.copyOf(diagnostics);
    }
}
