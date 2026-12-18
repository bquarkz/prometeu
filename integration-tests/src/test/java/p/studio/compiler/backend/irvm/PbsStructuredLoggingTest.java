package p.studio.compiler.backend.irvm;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.compiler.exceptions.BuildException;
import p.studio.compiler.messages.BuilderPipelineConfig;
import p.studio.compiler.models.BuilderPipelineContext;
import p.studio.test.PbxInspector;
import p.studio.test.RustBackendPipeline;
import p.studio.utilities.logs.LogAggregator;

class PbsStructuredLoggingTest {
    private record SyscallDecl(
            String module, String name, int version, int argSlots, int retSlots) {}

    @Test
    void allScalarHelpersEmitVersionedLogSyscallDeclarations(@TempDir Path root) throws Exception {
        Files.writeString(
                root.resolve("prometeu.json"),
                """
                {"name":"log-example","version":"1.0.0","language":"pbs","stdlib":"1",
                 "target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[]}
                """);
        var source = Files.createDirectories(root.resolve("src"));
        Files.writeString(source.resolve("mod.barrel"), "pub fn frame() -> void;");
        Files.writeString(
                source.resolve("main.pbs"),
                """
                import { Log } from @sdk:log;
                [Frame] fn frame() -> void {
                    if !Log.enabled(2) { return; }
                    let fields = new array<str>(7);
                    fields[0] = Log.text_field("text", "Quote: \\" and backslash: \\\\");
                    fields[1] = Log.int32_field("count", -42);
                    let maximum: long = 9223372036854775807;
                    fields[2] = Log.int64_field("signed", -maximum - 1);
                    fields[3] = Log.uint64_field("unsigned", -1 as long);
                    fields[4] = Log.float64_field("ratio", 0.125);
                    fields[5] = Log.boolean_field("ready", true);
                    fields[6] = Log.null_field("empty");
                    let _emitted = Log.event(2, "demo.values", "demo", "{{values}} {text}: {count}", 65535, fields);
                    Log.report(41000, "{}");
                }
                """);

        var context =
                BuilderPipelineContext.fromConfig(
                        new BuilderPipelineConfig(false, root.toString()));
        try {
            RustBackendPipeline.create().compile(context, LogAggregator.empty());
        } catch (BuildException failure) {
            throw new AssertionError(
                    "Unexpected compiler diagnostics: "
                            + failure.getDiagnostics().stream()
                                    .map(issue -> issue.getCode() + ": " + issue.getMessage())
                                    .toList(),
                    failure);
        }

        assertEquals(
                Set.of(
                        new SyscallDecl("log", "emit", 1, 2, 1),
                        new SyscallDecl("log", "enabled", 1, 1, 1),
                        new SyscallDecl("log", "encode_field", 1, 3, 1),
                        new SyscallDecl("log", "encode_event", 1, 5, 1)),
                StreamSupport.stream(
                                PbxInspector.inspect(context.bytecodeBytes)
                                        .path("syscalls")
                                        .spliterator(),
                                false)
                        .map(call ->
                                new SyscallDecl(
                                        call.path("module").asText(),
                                        call.path("name").asText(),
                                        call.path("version").asInt(),
                                        call.path("arg_slots").asInt(),
                                        call.path("ret_slots").asInt()))
                        .collect(Collectors.toSet()));
    }
}
