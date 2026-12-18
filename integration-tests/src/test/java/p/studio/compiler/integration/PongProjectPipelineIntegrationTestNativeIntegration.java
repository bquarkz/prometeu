package p.studio.compiler.integration;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.compiler.messages.BuilderPipelineConfig;
import p.studio.compiler.models.BuilderPipelineContext;
import p.studio.core.project.ScenePlayCompositionFiles;
import p.studio.test.RustBackendPipeline;
import p.studio.utilities.logs.LogAggregator;

@Tag("integration")
class PongProjectPipelineIntegrationTestNativeIntegration {
    @TempDir Path projectRoot;

    @BeforeEach
    void copyPong() throws IOException {
        projectRoot = projectRoot.toRealPath();
        var source =
                Path.of(System.getProperty("studio.test.pong", "../../test-projects/pong"))
                        .toRealPath();
        for (String name : List.of("prometeu.json", "src", "assets", "scenes", "prefabs")) {
            var entry = source.resolve(name);
            try (var files = Files.walk(entry)) {
                for (var file : files.toList()) {
                    var relative = source.relativize(file);
                    var target = projectRoot.resolve(relative);
                    if (Files.isDirectory(file)) {
                        Files.createDirectories(target);
                    } else if (!relative.equals(Path.of("assets/.prometeu/cache.json"))) {
                        Files.copy(file, target);
                    }
                }
            }
        }
    }

    private BuilderPipelineContext context(BuilderPipelineConfig config) {
        var context = BuilderPipelineContext.fromConfig(config);
        context.scenePlay = ScenePlayCompositionFiles.read(projectRoot);
        return context;
    }

    @Test
    void compileShouldProduceInMemoryBytecodeWithoutWritingProgramBytecode() throws IOException {
        final var outputPath = resetOutput(projectRoot);
        final var logs = bufferedLogs();
        final var context = context(new BuilderPipelineConfig(false, projectRoot.toString()));

        final var result =
                assertDoesNotThrow(
                        () -> RustBackendPipeline.create().compile(context, logs),
                        () -> "compile unexpectedly failed for " + projectRoot);

        assertNotNull(result.analysisSnapshot(), "compile must retain analysis snapshot");
        assertNotNull(result.diagnostics(), "compile must expose diagnostics collection");
        assertNotNull(result.bytecodeBytes(), "compile must expose bytecode bytes");
        assertTrue(
                result.bytecodeBytes().length > 0, "compile must expose non-empty bytecode bytes");
        assertFalse(Files.exists(outputPath), "compile must not write output: " + outputPath);
    }

    @Test
    void buildShouldWriteProgramBytecode() throws IOException {
        final var outputPath = resetOutput(projectRoot);
        final var logs = bufferedLogs();
        final var context = context(new BuilderPipelineConfig(false, projectRoot.toString()));

        final var result =
                assertDoesNotThrow(
                        () -> RustBackendPipeline.create().build(context, logs),
                        () -> "build unexpectedly failed for " + projectRoot);
        assertNotNull(result.diagnostics(), "build must expose diagnostics collection");
        assertNotNull(result.compileResult(), "build must retain compile payload");
        assertNotNull(
                result.compileResult().analysisSnapshot(), "build must retain analysis payload");
        assertEquals(
                outputPath,
                result.bytecodeArtifactPath(),
                "build must expose written artifact path");
        assertTrue(Files.exists(outputPath), "build did not write output: " + outputPath);
        assertTrue(Files.size(outputPath) > 0, "build wrote empty bytecode file: " + outputPath);
    }

    private Path resetOutput(final Path projectRoot) throws IOException {
        final var outputPath = projectRoot.resolve("build").resolve("program.pbx");
        Files.createDirectories(outputPath.getParent());
        Files.deleteIfExists(outputPath);
        return outputPath;
    }

    private LogAggregator bufferedLogs() {
        final var logsOut = new StringBuilder();
        return LogAggregator.with(line -> {
            logsOut.append(line);
            if (!line.endsWith("\n")) {
                logsOut.append('\n');
            }
        });
    }
}
