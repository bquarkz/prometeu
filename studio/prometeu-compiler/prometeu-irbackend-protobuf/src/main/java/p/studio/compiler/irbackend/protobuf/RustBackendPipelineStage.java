package p.studio.compiler.irbackend.protobuf;

import com.fasterxml.jackson.databind.ObjectMapper;
import p.studio.compiler.messages.BuildingIssueSink;
import p.studio.compiler.models.BuilderPipelineContext;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.diagnostics.DiagnosticContext;
import p.studio.compiler.source.diagnostics.FailureKind;
import p.studio.compiler.source.diagnostics.VerificationContext;
import p.studio.compiler.source.diagnostics.RelatedSpan;
import p.studio.compiler.source.diagnostics.DiagnosticDescriptions;
import p.studio.compiler.source.diagnostics.SourceAttribution;
import p.studio.compiler.workspaces.PipelineStage;
import p.studio.utilities.logs.LogAggregator;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Map;
import java.util.Objects;

/** Runs the explicitly selected local compiler on the assembled graph. */
public final class RustBackendPipelineStage implements PipelineStage {
    private final Path executable;
    private final java.util.function.BiConsumer<String, Long> timing;
    public RustBackendPipelineStage(Path executable) {
        this(executable, (phase, nanos) -> {});
    }

    /** Optional monotonic timing observer; measurements are in nanoseconds. */
    public RustBackendPipelineStage(Path executable, java.util.function.BiConsumer<String, Long> timing) {
        this.executable = Objects.requireNonNull(executable).toAbsolutePath();
        this.timing = Objects.requireNonNull(timing);
    }
    @Override
    public BuildingIssueSink run(BuilderPipelineContext ctx, LogAggregator logs) {
        if (ctx.irBackend == null) {
            return BuildingIssueSink.empty().report(b -> b.error(true).phase("RUST_BACKEND")
                    .code("MARSHAL_FORMAT_STAGE_INPUT_MISSING").message("IRBackend input is missing")
                    .context(DiagnosticContext.unknown().withStage("RUST_BACKEND").withFailureKind(FailureKind.INTERNAL_FAILURE)));
        }
        Path directory = null;
        try {
            directory = Files.createTempDirectory("prometeu-compiler-");
            var input = directory.resolve("input.pb");
            var output = directory.resolve("program.pbx");
            long phaseStart = System.nanoTime();
            Files.write(input, new IRBackendProtobufCodec().encodeStructural(ctx.irBackend, ctx.config.vmProfile()));
            timing.accept("serialize", System.nanoTime() - phaseStart);
            if (!Files.isRegularFile(executable) || !Files.isExecutable(executable)) {
                throw new NoSuchFileException(executable.toString());
            }
            phaseStart = System.nanoTime();
            var process = new ProcessBuilder(executable.toString(), "compile", "--input", input.toString(), "--output", output.toString(), "--profile", ctx.config.vmProfile())
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            var captured = new java.io.ByteArrayOutputStream();
            var reader = Thread.ofVirtual().start(() -> {
                try (var stream = process.getErrorStream()) {
                    byte[] buffer = new byte[8192];
                    int count;
                    while ((count = stream.read(buffer)) != -1) {
                        int remaining = 1024 * 1024 - captured.size();
                        if (remaining > 0) captured.write(buffer, 0, Math.min(count, remaining));
                    }
                } catch (java.io.IOException ignored) {
                    // The controlling thread closes the stream when abandoning the process.
                }
            });
            int status;
            try {
                if (!process.waitFor(2, java.util.concurrent.TimeUnit.MINUTES)) {
                    terminate(process);
                    closeAsync(process.getErrorStream());
                    throw new java.io.IOException("compiler timed out");
                }
                status = process.exitValue();
                reader.join(1000);
                if (reader.isAlive()) {
                    terminate(process);
                    closeAsync(process.getErrorStream());
                    throw new java.io.IOException("compiler diagnostic stream did not close");
                }
            } catch (InterruptedException e) {
                terminate(process);
                closeAsync(process.getErrorStream());
                Thread.currentThread().interrupt();
                throw e;
            }
            timing.accept("process", System.nanoTime() - phaseStart);
            if (status != 0) {
                var json = new ObjectMapper().readTree(captured.toByteArray());
                if (json == null || json.path("version").asInt() != 1 || !json.path("code").isTextual() || !json.path("message").isTextual()) throw new java.io.IOException("invalid compiler diagnostic");
                var diagnostic = json.path("diagnostic");
                var rawSpan = diagnostic.path("span");
                Span span = null;
                if (rawSpan.path("file_id").canConvertToInt() && rawSpan.path("start").canConvertToInt() && rawSpan.path("end").canConvertToInt() && rawSpan.path("file_id").asInt() >= 0 && rawSpan.path("start").asInt() >= 0 && rawSpan.path("end").asInt() >= rawSpan.path("start").asInt())
                    span = new Span(new FileId(rawSpan.path("file_id").asInt()), rawSpan.path("start").asInt(), rawSpan.path("end").asInt());
                var attribution = switch (diagnostic.path("attribution").asText()) {
                    case "source" -> SourceAttribution.source(span);
                    case "source-context" -> SourceAttribution.function(span);
                    case "generated" -> SourceAttribution.generated(span);
                    default -> SourceAttribution.unknown("unknown");
                };
                var parameters = new java.util.LinkedHashMap<String, Object>();
                parameters.put("path", json.path("path").asText(""));
                parameters.put("exitStatus", status);
                var rawParameters = diagnostic.path("parameters");
                if (rawParameters.isObject()) rawParameters.fields().forEachRemaining(entry -> {
                    var value = entry.getValue();
                    if (value.isIntegralNumber() && value.canConvertToInt() && value.asInt() >= 0)
                        parameters.put(entry.getKey(), value.asInt());
                });
                var resource = json.path("resource");
                boolean limited = "resource_limit".equals(json.path("code").asText())
                        && resource.path("resource").isTextual() && resource.path("requested").canConvertToLong()
                        && resource.path("limit").canConvertToLong();
                if (limited) {
                    parameters.put("resource", resource.path("resource").asText());
                    parameters.put("actual", resource.path("requested").longValue());
                    parameters.put("limit", resource.path("limit").longValue());
                }
                var enrichment = new java.util.LinkedHashMap<String, Object>();
                if (diagnostic.isObject()) enrichment.put("rustDiagnostic", new ObjectMapper().convertValue(diagnostic, Object.class));
                if (diagnostic.path("check_id").isTextual()) {
                    var facts = FactsCodec.decodeDiagnostic(diagnostic.path("semantic_facts"));
                    enrichment.putAll(DiagnosticDescriptions.describe(diagnostic.path("check_id").asText(), facts));
                }
                var baseContext = DiagnosticContext.unknown().withStage("RUST_BACKEND").withAttribution(attribution).withFailureKind(limited ? FailureKind.UNKNOWN : status == 4 ? FailureKind.INTERNAL_FAILURE : FailureKind.INFRASTRUCTURE_FAILURE)
                        .withParameters(parameters)
                        .withEnrichment(enrichment);
                final Span location = span;
                var rawPc = diagnostic.path("pc");
                final Integer pc = rawPc.isIntegralNumber() && rawPc.canConvertToInt() && rawPc.asInt() >= 0 ? rawPc.asInt() : null;
                var rawFunction = diagnostic.path("function_index");
                final Integer functionIndex = rawFunction.isIntegralNumber() && rawFunction.canConvertToInt() && rawFunction.asInt() >= 0 ? rawFunction.asInt() : null;
                var rawModule = diagnostic.path("module_name");
                var verification = pc == null || functionIndex == null ? null : new VerificationContext(
                        "lowering-output", null, "irvm-function", "byte", functionIndex, pc,
                        diagnostic.path("function_name").isTextual() ? diagnostic.path("function_name").asText() : null,
                        rawModule.isTextual() ? rawModule.asText() : null);
                var relatedSpan = diagnostic.path("related_function_span");
                var related = new java.util.ArrayList<RelatedSpan>();
                if (relatedSpan.path("file_id").canConvertToInt() && relatedSpan.path("start").canConvertToInt()
                        && relatedSpan.path("end").canConvertToInt() && relatedSpan.path("file_id").asInt() >= 0
                        && relatedSpan.path("start").asInt() >= 0 && relatedSpan.path("end").asInt() >= relatedSpan.path("start").asInt()) {
                    var enclosing = new Span(new FileId(relatedSpan.path("file_id").asInt()), relatedSpan.path("start").asInt(), relatedSpan.path("end").asInt());
                    related.add(new RelatedSpan("Enclosing function", enclosing, "function", "context"));
                }
                var context = new DiagnosticContext(baseContext.stageId(), verification, baseContext.attribution(),
                        baseContext.failureKind(), baseContext.parameters(), baseContext.enrichment());
                return BuildingIssueSink.empty().report(b -> b.error(true).phase("RUST_BACKEND").code(json.path("code").asText()).message(json.path("message").asText()).context(context)
                        .pc(pc).functionIndex(functionIndex).related(related).sourceSpan(location).fileId(location == null ? null : location.getFileId().getId()).start(location == null ? null : (int) location.getStart()).end(location == null ? null : (int) location.getEnd()));
            }
            phaseStart = System.nanoTime();
            if (!Files.isRegularFile(output)) throw new java.io.IOException("compiler produced no output");
            if (Files.size(output) > 64 * 1024 * 1024) throw new java.io.IOException("compiler output exceeds limit");
            ctx.bytecodeBytes = Files.readAllBytes(output);
            if (ctx.bytecodeBytes.length == 0) throw new java.io.IOException("compiler produced empty output");
            timing.accept("retrieve", System.nanoTime() - phaseStart);
            return BuildingIssueSink.empty();
        } catch (Exception e) {
            return BuildingIssueSink.empty().report(b -> b.error(true).phase("RUST_BACKEND").code(e instanceof java.nio.file.NoSuchFileException ? "RUST_BACKEND_EXECUTABLE_MISSING" : "RUST_BACKEND_OPERATION_FAILURE").message("Rust compiler failed: " + e.getMessage()).exception(e)
                    .context(DiagnosticContext.unknown().withFailureKind(FailureKind.INFRASTRUCTURE_FAILURE)));
        } finally {
            if (directory != null) {
                try (var paths = Files.walk(directory)) {
                    paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                        try { Files.deleteIfExists(path); } catch (java.io.IOException ignored) { }
                    });
                } catch (java.io.IOException ignored) { }
            }
        }
    }
    private static void terminate(Process process) {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
    }

    private static void closeAsync(java.io.InputStream stream) {
        // A concurrent read may hold the stream lock, so closing must not block the build.
        Thread.ofVirtual().start(() -> {
            try { stream.close(); } catch (java.io.IOException ignored) { }
        });
    }

}
