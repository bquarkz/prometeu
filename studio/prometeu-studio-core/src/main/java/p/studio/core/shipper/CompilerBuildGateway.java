package p.studio.core.shipper;

import p.studio.api.project.ProjectReference;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import p.studio.api.diagnostic.StudioDiagnostic;
import java.util.function.Consumer;

public interface CompilerBuildGateway {
    record NativeSceneTarget(p.studio.api.assets.AssetBudgets.Profile profile, Map<String, String> executables) {
        public NativeSceneTarget {
            java.util.Objects.requireNonNull(profile);
            executables = Map.copyOf(executables);
        }
    }
    CompilerBuildOutput compile(ProjectReference project, Consumer<String> logSink);
    default CompilerBuildOutput compile(ProjectReference project, p.studio.api.automation.BuildSelection selection,
            Path outputDirectory, Consumer<String> logSink) {
        if (!selection.production()) throw new UnsupportedOperationException("Test target compilation is not composed");
        if(!outputDirectory.toAbsolutePath().normalize().equals(project.rootPath().resolve("build")))
            throw new UnsupportedOperationException("Exclusive production output is not supported by this compiler adapter");
        return compile(project, logSink);
    }

    /** Internal ScenePlay target selection; generic compilers must not silently ignore it. */
    default CompilerBuildOutput compile(ProjectReference project, p.studio.api.automation.BuildSelection selection,
            Path outputDirectory, Consumer<String> logSink, boolean nativeScene) {
        if (nativeScene) throw new UnsupportedOperationException("Native ScenePlay is not supported by this compiler");
        return compile(project, selection, outputDirectory, logSink);
    }

    default CompilerBuildOutput compile(ProjectReference project, p.studio.api.automation.BuildSelection selection,
            Path outputDirectory, Consumer<String> logSink, boolean nativeScene,
            p.studio.api.project.ProjectLocalStudioSetup setup) {
        return compile(project, selection, outputDirectory, logSink, nativeScene);
    }

    record CompilerBuildOutput(Path bytecodeArtifact, List<String> requiredCapabilities,
                               List<StudioDiagnostic> issues, Map<String, Object> context,
                               p.studio.api.execution.ExecutionSources executionSources) {
        public CompilerBuildOutput(Path bytecodeArtifact, List<String> requiredCapabilities,
                                   List<StudioDiagnostic> issues, Map<String, Object> context) {
            this(bytecodeArtifact, requiredCapabilities, issues, context, p.studio.api.execution.ExecutionSources.EMPTY);
        }
        public CompilerBuildOutput(Path bytecodeArtifact, List<String> requiredCapabilities) {
            this(bytecodeArtifact, requiredCapabilities, List.of(), Map.of());
        }
        public CompilerBuildOutput {
            bytecodeArtifact = bytecodeArtifact == null ? null : bytecodeArtifact.toAbsolutePath().normalize();
            requiredCapabilities = List.copyOf(requiredCapabilities);
            issues = List.copyOf(issues); context = p.studio.api.values.ValueMaps.object(context);
            executionSources = java.util.Objects.requireNonNull(executionSources);
        }
    }
}
