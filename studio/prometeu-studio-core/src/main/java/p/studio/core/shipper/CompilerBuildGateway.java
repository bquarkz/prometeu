package p.studio.core.shipper;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import p.studio.api.assets.AssetBudgets.Profile;
import p.studio.api.automation.BuildSelection;
import p.studio.api.diagnostic.StudioDiagnostic;
import p.studio.api.execution.ExecutionSources;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.project.ProjectReference;
import p.studio.api.values.ValueMaps;

public interface CompilerBuildGateway {
    record NativeSceneTarget(Profile profile, Map<String, String> executables) {
        public NativeSceneTarget {
            Objects.requireNonNull(profile);
            executables = Map.copyOf(executables);
        }
    }

    CompilerBuildOutput compile(ProjectReference project, Consumer<String> logSink);

    default CompilerBuildOutput compile(
            ProjectReference project,
            BuildSelection selection,
            Path outputDirectory,
            Consumer<String> logSink) {
        if (!selection.production())
            throw new UnsupportedOperationException("Test target compilation is not composed");
        if (!outputDirectory
                .toAbsolutePath()
                .normalize()
                .equals(project.rootPath().resolve("build")))
            throw new UnsupportedOperationException(
                    "Exclusive production output is not supported by this compiler adapter");
        return compile(project, logSink);
    }

    /** Internal ScenePlay target selection; generic compilers must not silently ignore it. */
    default CompilerBuildOutput compile(
            ProjectReference project,
            BuildSelection selection,
            Path outputDirectory,
            Consumer<String> logSink,
            boolean nativeScene) {
        if (nativeScene)
            throw new UnsupportedOperationException(
                    "Native ScenePlay is not supported by this compiler");
        return compile(project, selection, outputDirectory, logSink);
    }

    default CompilerBuildOutput compile(
            ProjectReference project,
            BuildSelection selection,
            Path outputDirectory,
            Consumer<String> logSink,
            boolean nativeScene,
            ProjectLocalStudioSetup setup) {
        return compile(project, selection, outputDirectory, logSink, nativeScene);
    }

    default CompilerBuildOutput compile(
            ProjectReference project,
            BuildSelection selection,
            Path outputDirectory,
            Consumer<String> logSink,
            boolean nativeScene,
            ProjectLocalStudioSetup setup,
            Map<Path, String> capturedScenes) {
        if (capturedScenes != null)
            throw new UnsupportedOperationException(
                    "Captured Scenes are not supported by this compiler");
        return compile(project, selection, outputDirectory, logSink, nativeScene, setup);
    }

    record CompilerBuildOutput(
            Path bytecodeArtifact,
            List<String> requiredCapabilities,
            List<StudioDiagnostic> issues,
            Map<String, Object> context,
            ExecutionSources executionSources) {
        public CompilerBuildOutput(
                Path bytecodeArtifact,
                List<String> requiredCapabilities,
                List<StudioDiagnostic> issues,
                Map<String, Object> context) {
            this(bytecodeArtifact, requiredCapabilities, issues, context, ExecutionSources.EMPTY);
        }

        public CompilerBuildOutput(Path bytecodeArtifact, List<String> requiredCapabilities) {
            this(bytecodeArtifact, requiredCapabilities, List.of(), Map.of());
        }

        public CompilerBuildOutput {
            bytecodeArtifact =
                    bytecodeArtifact == null ? null : bytecodeArtifact.toAbsolutePath().normalize();
            requiredCapabilities = List.copyOf(requiredCapabilities);
            issues = List.copyOf(issues);
            context = ValueMaps.object(context);
            executionSources = Objects.requireNonNull(executionSources);
        }
    }
}
