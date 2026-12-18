package p.studio.compiler.workspaces.stages;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import lombok.extern.slf4j.Slf4j;
import p.studio.compiler.messages.BuildingIssueSink;
import p.studio.compiler.models.BuilderPipelineContext;
import p.studio.compiler.source.diagnostics.DiagnosticContext;
import p.studio.compiler.source.diagnostics.FailureKind;
import p.studio.compiler.workspaces.PipelineStage;
import p.studio.utilities.logs.LogAggregator;

@Slf4j
public class WriteBytecodeArtifactPipelineStage implements PipelineStage {
    private static final String OUTPUT_DIR = "build";
    private static final String OUTPUT_FILE = "program.pbx";

    @Override
    public BuildingIssueSink run(final BuilderPipelineContext ctx, final LogAggregator logs) {
        if (ctx.rootProjectPathCanon == null) {
            return BuildingIssueSink.empty()
                    .report(builder ->
                            builder.error(true)
                                    .phase("BACKEND_WRITE_ARTIFACT")
                                    .code("MARSHAL_FORMAT_STAGE_INPUT_MISSING")
                                    .message(
                                            "[BUILD]: root project path is missing before WriteBytecodeArtifact stage"));
        }

        final var bytes = ctx.bytecodeBytes;
        if (bytes == null || bytes.length == 0) {
            return BuildingIssueSink.empty()
                    .report(builder ->
                            builder.error(true)
                                    .phase("BACKEND_WRITE_ARTIFACT")
                                    .code("MARSHAL_FORMAT_STAGE_INPUT_MISSING")
                                    .message(
                                            "[BUILD]: bytecode bytes are missing before WriteBytecodeArtifact stage"));
        }

        if (!"production".equals(ctx.config.buildTargetId())
                && ctx.config.outputDirectory() == null)
            return BuildingIssueSink.empty()
                    .report(b ->
                            b.error(true)
                                    .code("TEST_TARGET_OUTPUT_REQUIRED")
                                    .message(
                                            "Test builds require an exclusive target/build output directory"));
        final var outputDir =
                ctx.config.outputDirectory() == null
                        ? ctx.rootProjectPathCanon.resolve(OUTPUT_DIR)
                        : ctx.config.outputDirectory().toAbsolutePath().normalize();
        final var outputPath = outputDir.resolve(OUTPUT_FILE);
        try {
            var existingParent = outputDir;
            while (existingParent != null
                    && !Files.exists(existingParent, java.nio.file.LinkOption.NOFOLLOW_LINKS))
                existingParent = existingParent.getParent();
            if (existingParent == null
                    || !existingParent
                            .toRealPath()
                            .startsWith(ctx.rootProjectPathCanon.toRealPath()))
                throw new IOException("Build output escapes the project");
            Files.createDirectories(outputDir);
            if (!outputDir.toRealPath().startsWith(ctx.rootProjectPathCanon.toRealPath()))
                throw new IOException("Build output escapes the project");
            Files.write(
                    outputPath,
                    bytes,
                    "production".equals(ctx.config.buildTargetId())
                            ? StandardOpenOption.CREATE
                            : StandardOpenOption.CREATE_NEW,
                    "production".equals(ctx.config.buildTargetId())
                            ? StandardOpenOption.TRUNCATE_EXISTING
                            : StandardOpenOption.WRITE,
                    StandardOpenOption.WRITE);
            ctx.bytecodeArtifactPath = outputPath;
            logs.using(log).info("[BUILD]: wrote bytecode artifact to " + outputPath);
            return BuildingIssueSink.empty();
        } catch (IOException e) {
            return BuildingIssueSink.empty()
                    .report(builder ->
                            builder.error(true)
                                    .phase("BACKEND_WRITE_ARTIFACT")
                                    .code("MARSHAL_ARTIFACT_WRITE_FAILED")
                                    .context(
                                            new DiagnosticContext(
                                                    "BACKEND_WRITE_ARTIFACT",
                                                    null,
                                                    null,
                                                    FailureKind.INFRASTRUCTURE_FAILURE,
                                                    java.util.Map.of(
                                                            "outputPath", outputPath.toString())))
                                    .message(
                                            "[BUILD]: failed to write bytecode artifact: "
                                                    + outputPath)
                                    .exception(e));
        }
    }
}
