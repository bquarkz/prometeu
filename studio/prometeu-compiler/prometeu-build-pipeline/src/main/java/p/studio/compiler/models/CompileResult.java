package p.studio.compiler.models;

import java.util.Arrays;
import java.util.List;
import p.studio.compiler.messages.BuildingIssue;

public record CompileResult(
        AnalysisSnapshot analysisSnapshot, List<BuildingIssue> diagnostics, byte[] bytecodeBytes) {
    public CompileResult {
        diagnostics = List.copyOf(diagnostics);
        bytecodeBytes =
                bytecodeBytes == null ? null : Arrays.copyOf(bytecodeBytes, bytecodeBytes.length);
    }
}
