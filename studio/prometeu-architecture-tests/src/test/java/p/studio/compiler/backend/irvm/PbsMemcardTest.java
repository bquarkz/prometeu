package p.studio.compiler.backend.irvm;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.compiler.messages.*;
import p.studio.compiler.models.*;
import p.studio.compiler.pbs.PbsFrontendCompiler;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.workspaces.BuilderPipelineService;
import p.studio.utilities.logs.LogAggregator;

class PbsMemcardTest {
    @TempDir Path root;

    private Path project(String source, String configuration) throws Exception {
        Files.createDirectories(root.resolve("src"));
        Files.writeString(
                root.resolve("prometeu.json"),
                "{\"name\":\"memcard\",\"version\":\"1\",\"language\":\"pbs\",\"stdlib\":\"1\",\"target\":\"Game\",\"dependencies\":[],\"manifest_version\":2,\"app_id\":\"00000000-0000-4000-8000-0000ffffffff\",\"identity_sha256\":\"0000000000000000000000000000000000000000000000000000000000000000\""
                        + configuration
                        + "}");
        Files.writeString(root.resolve("src/mod.barrel"), "pub fn frame() -> void;");
        Files.writeString(root.resolve("src/main.pbs"), source);
        return root;
    }

    @Test
    void carrierIsNominalInSourceAndSdkOriginCannotBeForged() throws Exception {
        String prefix =
                """
                import {Mem, MemcardBuffer} from @sdk:mem;
                [MemcardBoot] fn boot(context: long) -> int { return 0; }
                """;
        for (var body :
                List.of(
                        "let bad = new MemcardBuffer();",
                        "let bad = new MemcardBuffer(true);",
                        "let bad = new MemcardBuffer(4 as long);",
                        "let bytes = new array<int>(4); Mem.slot_write(1 as long, 0, 0, bytes, 0, 4);",
                        "let bytes = new MemcardBuffer(4); let ordinary: array<int> = bytes;")) {
            project(prefix + "[Frame] fn frame() -> void {" + body + "}", ",\"memcard_slots\":1");
            var analysis =
                    BuilderPipelineService.INSTANCE.analyze(
                            BuilderPipelineContext.fromConfig(
                                    new BuilderPipelineConfig(false, root.toString())),
                            LogAggregator.empty());
            assertTrue(analysis.diagnostics().stream().anyMatch(d -> d.isError()), body);
        }
        var diagnostics = DiagnosticSink.empty();
        new PbsFrontendCompiler()
                .compileFile(
                        new FileId(0), "[SdkMemcardBuffer] declare struct Fake() {}", diagnostics);
        assertTrue(diagnostics.hasErrors(), "User source must not grant the native carrier layout");
    }
}
