package p.studio.core.execution;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.function.BooleanSupplier;
import p.studio.api.execution.DebugBreakpointBinding;
import p.studio.api.execution.ExecutionSources;
import p.studio.api.project.ProjectLocalStudioState.CodeBreakpoint;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;
import p.studio.core.runtime.RuntimeConnection;
import p.studio.core.runtime.RuntimeGateway;
import p.studio.api.project.ProjectReference;

/** Resolves and confirms intents against the image admitted by one Play connection. */
final class BreakpointBinder {
    private static final int PAGE = 16, MAX_MAPPINGS = 1_000_000;
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);

    static List<DebugBreakpointBinding> synchronize(ProjectReference project, String runId, ExecutionSources capture,
            List<CodeBreakpoint> intents, RuntimeConnection runtime, RuntimeGateway gateway, BooleanSupplier cancelled) {
        for (int attempt=0;attempt<3;attempt++) {
            try {
                var bindings=bind(project,runId,capture,intents,runtime,gateway,cancelled);
                var desired=new java.util.TreeSet<Long>();
                for(var binding:bindings)if(binding.pc()!=null)desired.add(binding.pc());
                for(long pc:readBreakpoints(runtime,cancelled)) {
                    if(!desired.contains(pc)) {
                        if(cancelled.getAsBoolean())throw new CancellationException();
                        var reply=parse(runtime.debugBreakpoint(pc,false).join());
                        if(integer(reply,"pc")!=pc||!reply.path("enabled").isBoolean()||reply.path("enabled").booleanValue())
                            throw new IllegalStateException("Invalid breakpoint removal confirmation");
                    }
                }
                if(!readBreakpoints(runtime,cancelled).equals(desired))throw new IllegalStateException("Breakpoint set was not confirmed");
                return bindings;
            } catch(CompletionException | IllegalStateException failure) {
                Throwable cause=failure;
                while(cause instanceof CompletionException && cause.getCause()!=null)cause=cause.getCause();
                String message=cause.getMessage();
                if(!(cause instanceof IllegalStateException) || !("stale_epoch".equals(message)||"Stale debug response".equals(message)) || attempt==2)throw failure;
            }
        }
        throw new IllegalStateException("Breakpoint synchronization failed");
    }

    private static java.util.SortedSet<Long> readBreakpoints(RuntimeConnection runtime,BooleanSupplier cancelled) {
        var points=new java.util.TreeSet<Long>();long expected=-1;
        for(int start=0;start<=4096;start+=PAGE){
            if(cancelled.getAsBoolean())throw new CancellationException();
            var response=parse(runtime.debugBreakpoints(start,PAGE).join());
            long total=integer(response,"total");var array=response.path("breakpoints");
            if(expected<0)expected=total;
            if(total!=expected||total>4096||integer(response,"start")!=start||integer(response,"limit")!=PAGE
                    ||!array.isArray()||array.size()>PAGE||array.size()>total-start)
                throw new IllegalStateException("Invalid breakpoint page");
            for(var item:array){
                if(!item.isIntegralNumber()||!item.canConvertToLong()||item.longValue()<0||item.longValue()>0xffff_ffffL
                        ||!points.add(item.longValue()))throw new IllegalStateException("Invalid breakpoint address");
            }
            if(points.size()==total)return points;
            if(array.size()!=PAGE)throw new IllegalStateException("Incomplete breakpoint page");
        }
        throw new IllegalStateException("Breakpoint count limit exceeded");
    }

    static List<DebugBreakpointBinding> bind(ProjectReference project, String runId, ExecutionSources capture,
            List<CodeBreakpoint> intents, RuntimeConnection runtime, RuntimeGateway gateway, BooleanSupplier cancelled) {
        if (!runtime.supportsDebugWire()) throw new UnsupportedOperationException("Runtime debug protocol unavailable");
        if (capture.programSha256().isEmpty() || !capture.programSha256().equals(runtime.verifiedProgramSha256()))
            throw new IllegalStateException("Debug program identity is not confirmed");
        List<BreakpointResolver.Mapping> mappings = null;
        boolean needsMappings = intents.stream().anyMatch(CodeBreakpoint::enabled);
        if (needsMappings) mappings = readMappings(runtime, cancelled);
        var result = new ArrayList<DebugBreakpointBinding>(intents.size());
        var installed = new java.util.HashMap<CodeDocumentRef,java.util.Optional<RuntimeGateway.InstalledSourceIdentity>>();
        for (var point : intents) {
            if (cancelled.getAsBoolean()) throw new CancellationException();
            var status = DebugBreakpointBinding.Status.DISABLED;
            Long pc = null;
            if (point.enabled()) {
                var identity = point.source().kind() == CodeDocumentRef.Kind.INSTALLED
                        ? installed.computeIfAbsent(point.source(), ref -> gateway.resolveInstalledSource(project,ref,cancelled))
                        : java.util.Optional.<RuntimeGateway.InstalledSourceIdentity>empty();
                var matching = capture.sources().values().stream().filter(source -> matches(project.rootPath(), point.source(), source, identity)).toList();
                if (matching.isEmpty()) status = DebugBreakpointBinding.Status.SOURCE_UNAVAILABLE;
                else if (matching.size() != 1) status = DebugBreakpointBinding.Status.AMBIGUOUS;
                else {
                    var resolved = BreakpointResolver.resolve(matching.getFirst(), point.revision(), point.line(), mappings);
                    if (resolved.status() == BreakpointResolver.Status.RESOLVED) {
                        var reply = parse(runtime.debugBreakpoint(resolved.pc(), true).join());
                        if (!reply.path("pc").isIntegralNumber() || reply.path("pc").asLong(-1) != resolved.pc()
                                || !reply.path("enabled").isBoolean() || !reply.path("enabled").booleanValue())
                            throw new IllegalStateException("Invalid breakpoint confirmation");
                        status = DebugBreakpointBinding.Status.CONFIRMED;
                        pc = (long)resolved.pc();
                    } else status = DebugBreakpointBinding.Status.valueOf(resolved.status().name());
                }
            }
            result.add(new DebugBreakpointBinding(point, runId, capture.programSha256(), status, pc));
        }
        return List.copyOf(result);
    }

    private static List<BreakpointResolver.Mapping> readMappings(RuntimeConnection runtime, BooleanSupplier cancelled) {
        var mappings = new ArrayList<BreakpointResolver.Mapping>();
        for (int start = 0; start < MAX_MAPPINGS; start += PAGE) {
            if (cancelled.getAsBoolean()) throw new CancellationException();
            final JsonNode response;
            try { response = parse(runtime.debugMappings(start, PAGE).join()); }
            catch (CompletionException failure) {
                if (start == 0 && failure.getCause() instanceof IllegalStateException
                        && "symbols_unavailable".equals(failure.getCause().getMessage())) return null;
                throw failure;
            }
            var values = response.path("mappings");
            if (!values.isArray() || values.size() > PAGE || response.path("start").asLong(-1) != start
                    || response.path("limit").asInt(-1) != PAGE) throw new IllegalStateException("Invalid mapping page");
            for (var value : values) {
                long pc = integer(value, "pc"), file = integer(value, "file");
                long from = integer(value, "start"), to = integer(value, "end");
                if (pc > Integer.MAX_VALUE || from > Integer.MAX_VALUE || to > Integer.MAX_VALUE || to < from)
                    throw new IllegalStateException("Invalid source mapping");
                if (file <= Integer.MAX_VALUE) mappings.add(new BreakpointResolver.Mapping((int)pc, (int)file, (int)from, (int)to));
            }
            if (values.size() < PAGE) return mappings;
        }
        throw new IllegalStateException("Debug source mapping limit exceeded");
    }

    private static long integer(JsonNode value, String key) {
        var field = value.path(key);
        if (!field.isIntegralNumber() || !field.canConvertToLong() || field.longValue() < 0 || field.longValue() > 0xffff_ffffL)
            throw new IllegalStateException("Invalid debug integer: " + key);
        return field.longValue();
    }

    private static JsonNode parse(byte[] value) {
        try {
            var parsed = JSON.readTree(value);
            if (parsed == null || !parsed.isObject()) throw new IllegalStateException("Invalid debug response");
            return parsed;
        } catch (IOException failure) { throw new IllegalStateException("Invalid debug response", failure); }
    }

    private static boolean matches(Path root, CodeDocumentRef reference, ExecutionSources.Source source,
                                   java.util.Optional<RuntimeGateway.InstalledSourceIdentity> installed) {
        try {
            if (reference.kind() == CodeDocumentRef.Kind.INSTALLED)
                return installed.isPresent() && installed.orElseThrow().revision().equals(source.sha256())
                        && sameFile(installed.orElseThrow().path(), Path.of(source.path()));
            Path base = root.toAbsolutePath().normalize();
            Path wanted = reference.kind() == CodeDocumentRef.Kind.FILE
                    ? base.resolve(reference.value()).normalize() : Path.of(reference.value()).toAbsolutePath().normalize();
            if (reference.kind() == CodeDocumentRef.Kind.FILE && !wanted.startsWith(base)) return false;
            if (reference.kind() == CodeDocumentRef.Kind.FILE && java.nio.file.Files.exists(wanted)) {
                try { if (!wanted.toRealPath().startsWith(base.toRealPath())) return false; }
                catch (IOException unavailable) { return false; }
            }
            return sameFile(wanted, Path.of(source.path()));
        } catch (InvalidPathException invalid) { return false; }
    }

    private static boolean sameFile(Path first, Path second) {
        if (first.toAbsolutePath().normalize().equals(second.toAbsolutePath().normalize())) return true;
        try { return java.nio.file.Files.isSameFile(first, second); }
        catch (IOException unavailable) { return false; }
    }
}
