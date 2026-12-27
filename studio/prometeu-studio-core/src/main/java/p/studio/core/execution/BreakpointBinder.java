package p.studio.core.execution;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.function.BooleanSupplier;
import p.studio.api.execution.DebugBreakpointBinding;
import p.studio.api.execution.ExecutionSources;
import p.studio.api.project.ProjectLocalStudioState.CodeBreakpoint;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;
import p.studio.api.project.ProjectReference;
import p.studio.core.project.ProjectSourceFileReader;
import p.studio.core.runtime.RuntimeConnection;
import p.studio.core.runtime.RuntimeGateway;

/** Resolves and confirms intents against the image admitted by one Play connection. */
final class BreakpointBinder {
    private static final int PAGE = 16, MAX_MAPPINGS = 1_000_000;

    static List<DebugBreakpointBinding> synchronize(
            ProjectReference project,
            String runId,
            ExecutionSources capture,
            List<CodeBreakpoint> intents,
            RuntimeConnection runtime,
            RuntimeGateway gateway,
            BooleanSupplier cancelled) {
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                var bindings = bind(project, runId, capture, intents, runtime, gateway, cancelled);
                var desired = new TreeSet<Long>();
                for (var binding : bindings) if (binding.pc() != null) desired.add(binding.pc());
                for (long pc : readBreakpoints(runtime, cancelled)) {
                    if (!desired.contains(pc)) {
                        if (cancelled.getAsBoolean()) throw new CancellationException();
                        var reply = runtime.debugBreakpoint(pc, false).join();
                        if (!(reply instanceof RuntimeConnection.Breakpoint ack)
                                || ack.pc() != pc
                                || ack.enabled())
                            throw new IllegalStateException(
                                    "Invalid breakpoint removal confirmation");
                    }
                }
                if (!readBreakpoints(runtime, cancelled).equals(desired))
                    throw new IllegalStateException("Breakpoint set was not confirmed");
                return bindings;
            } catch (CompletionException | IllegalStateException failure) {
                Throwable cause = failure;
                while (cause instanceof CompletionException && cause.getCause() != null)
                    cause = cause.getCause();
                String message = cause.getMessage();
                if (!(cause instanceof IllegalStateException)
                        || !("stale_epoch".equals(message)
                                || "Stale debug response".equals(message))
                        || attempt == 2) throw failure;
            }
        }
        throw new IllegalStateException("Breakpoint synchronization failed");
    }

    private static SortedSet<Long> readBreakpoints(
            RuntimeConnection runtime, BooleanSupplier cancelled) {
        var points = new TreeSet<Long>();
        long expected = -1;
        for (int start = 0; start <= 4096; start += PAGE) {
            if (cancelled.getAsBoolean()) throw new CancellationException();
            var raw = runtime.debugBreakpoints(start, PAGE).join();
            if (!(raw instanceof RuntimeConnection.Breakpoints response))
                throw new IllegalStateException("Invalid breakpoint page");
            long total = response.total();
            var array = response.values();
            if (expected < 0) expected = total;
            if (total != expected
                    || total > 4096
                    || response.start() != start
                    || response.limit() != PAGE
                    || array.size() > PAGE
                    || array.size() > total - start)
                throw new IllegalStateException("Invalid breakpoint page");
            for (var item : array) {
                if (item < 0 || item > 0xffff_ffffL || !points.add(item))
                    throw new IllegalStateException("Invalid breakpoint address");
            }
            if (points.size() == total) return points;
            if (array.size() != PAGE) throw new IllegalStateException("Incomplete breakpoint page");
        }
        throw new IllegalStateException("Breakpoint count limit exceeded");
    }

    static List<DebugBreakpointBinding> bind(
            ProjectReference project,
            String runId,
            ExecutionSources capture,
            List<CodeBreakpoint> intents,
            RuntimeConnection runtime,
            RuntimeGateway gateway,
            BooleanSupplier cancelled) {
        if (!runtime.supportsDebugWire())
            throw new UnsupportedOperationException("Runtime debug protocol unavailable");
        if (capture.programSha256().isEmpty()
                || !capture.programSha256().equals(runtime.verifiedProgramSha256()))
            throw new IllegalStateException("Debug program identity is not confirmed");
        List<BreakpointResolver.Mapping> mappings = null;
        boolean needsMappings = intents.stream().anyMatch(CodeBreakpoint::enabled);
        if (needsMappings) mappings = readMappings(runtime, cancelled);
        var result = new ArrayList<DebugBreakpointBinding>(intents.size());
        var installed =
                new HashMap<CodeDocumentRef, Optional<RuntimeGateway.InstalledSourceIdentity>>();
        for (var point : intents) {
            if (cancelled.getAsBoolean()) throw new CancellationException();
            var status = DebugBreakpointBinding.Status.DISABLED;
            Long pc = null;
            if (point.enabled()) {
                var identity =
                        point.source().kind() == CodeDocumentRef.Kind.INSTALLED
                                ? installed.computeIfAbsent(
                                        point.source(),
                                        ref ->
                                                gateway.resolveInstalledSource(
                                                        project, ref, cancelled))
                                : Optional.<RuntimeGateway.InstalledSourceIdentity>empty();
                var matching =
                        capture.sources().values().stream()
                                .filter(source ->
                                        matches(project.rootPath(), point.source(), source))
                                .toList();
                boolean installedSource = point.source().kind() == CodeDocumentRef.Kind.INSTALLED;
                if (installedSource && identity.isEmpty())
                    status = DebugBreakpointBinding.Status.SOURCE_UNAVAILABLE;
                else if (matching.isEmpty())
                    status = DebugBreakpointBinding.Status.SOURCE_NOT_CONSUMED;
                else if (matching.size() != 1)
                    status = DebugBreakpointBinding.Status.SOURCE_AMBIGUOUS;
                else if (installedSource
                        && !identity.orElseThrow()
                                .path()
                                .toString()
                                .equals(matching.getFirst().path()))
                    status = DebugBreakpointBinding.Status.SOURCE_UNAVAILABLE;
                else if (installedSource
                        && !identity.orElseThrow().revision().equals(matching.getFirst().sha256()))
                    status = DebugBreakpointBinding.Status.SOURCE_CHANGED;
                else {
                    var source = matching.getFirst();
                    var resolved =
                            BreakpointResolver.resolve(
                                    source, point.revision(), point.line(), mappings);
                    if (resolved.status() == BreakpointResolver.Status.RESOLVED) {
                        var dependencyIssue =
                                source.kind().equals("dependency")
                                        ? dependencyIssue(source, cancelled)
                                        : null;
                        if (dependencyIssue != null) {
                            result.add(
                                    new DebugBreakpointBinding(
                                            point,
                                            runId,
                                            capture.programSha256(),
                                            dependencyIssue,
                                            null));
                            continue;
                        }
                        if (cancelled.getAsBoolean()) throw new CancellationException();
                        var reply = runtime.debugBreakpoint(resolved.pc(), true).join();
                        if (!(reply instanceof RuntimeConnection.Breakpoint ack)
                                || ack.pc() != resolved.pc()
                                || !ack.enabled())
                            throw new IllegalStateException("Invalid breakpoint confirmation");
                        status = DebugBreakpointBinding.Status.CONFIRMED;
                        pc = (long) resolved.pc();
                    } else status = DebugBreakpointBinding.Status.valueOf(resolved.status().name());
                }
            }
            result.add(
                    new DebugBreakpointBinding(point, runId, capture.programSha256(), status, pc));
        }
        return List.copyOf(result);
    }

    private static DebugBreakpointBinding.Status dependencyIssue(
            ExecutionSources.Source source, BooleanSupplier cancelled) {
        var revision = dependencyRevision(source, cancelled);
        if (revision.isEmpty()) return DebugBreakpointBinding.Status.SOURCE_UNAVAILABLE;
        return revision.orElseThrow().equals(source.sha256())
                ? null
                : DebugBreakpointBinding.Status.SOURCE_CHANGED;
    }

    static Optional<String> dependencyRevision(
            ExecutionSources.Source source, BooleanSupplier cancelled) {
        try {
            return Optional.of(
                    ProjectSourceFileReader.readCapturedRevision(
                            Path.of(source.path()), cancelled));
        } catch (IOException
                | InvalidPathException
                | UnsupportedOperationException
                | SecurityException unavailable) {
            return Optional.empty();
        }
    }

    private static List<BreakpointResolver.Mapping> readMappings(
            RuntimeConnection runtime, BooleanSupplier cancelled) {
        var mappings = new ArrayList<BreakpointResolver.Mapping>();
        for (int start = 0; start < MAX_MAPPINGS; start += PAGE) {
            if (cancelled.getAsBoolean()) throw new CancellationException();
            final RuntimeConnection.DebugReply raw;
            try {
                raw = runtime.debugMappings(start, PAGE).join();
            } catch (CompletionException failure) {
                if (start == 0
                        && failure.getCause() instanceof IllegalStateException
                        && "symbols_unavailable".equals(failure.getCause().getMessage()))
                    return null;
                throw failure;
            }
            if (!(raw instanceof RuntimeConnection.Mappings response))
                throw new IllegalStateException("Invalid mapping page");
            var values = response.values();
            if (values.size() > PAGE || response.start() != start || response.limit() != PAGE)
                throw new IllegalStateException("Invalid mapping page");
            for (var value : values) {
                if (value.span() == null) throw new IllegalStateException("Invalid source mapping");
                long pc = value.pc(), file = value.span().file();
                long from = value.span().start(), to = value.span().end();
                if (pc < 0
                        || file < 0
                        || file > 0xffff_ffffL
                        || from < 0
                        || pc > Integer.MAX_VALUE
                        || from > Integer.MAX_VALUE
                        || to > Integer.MAX_VALUE
                        || to < from) throw new IllegalStateException("Invalid source mapping");
                if (file <= Integer.MAX_VALUE)
                    mappings.add(
                            new BreakpointResolver.Mapping(
                                    (int) pc, (int) file, (int) from, (int) to));
            }
            if (values.size() < PAGE) return mappings;
        }
        throw new IllegalStateException("Debug source mapping limit exceeded");
    }

    static boolean matches(Path root, CodeDocumentRef reference, ExecutionSources.Source source) {
        try {
            if (reference.kind() == CodeDocumentRef.Kind.INSTALLED)
                return source.kind().equals("sdk") && reference.equals(source.reference());
            if (reference.kind() == CodeDocumentRef.Kind.GENERATED)
                return source.kind().equals("generated") && reference.equals(source.reference());
            if (!source.kind().equals("source") && !source.kind().equals("dependency"))
                return false;
            if (reference.kind() == CodeDocumentRef.Kind.SOLUTION && source.reference() != null)
                return reference.equals(source.reference());
            Path base = root.toAbsolutePath().normalize();
            Path wanted =
                    reference.kind() == CodeDocumentRef.Kind.FILE
                            ? base.resolve(reference.value()).normalize()
                            : Path.of(reference.value()).toAbsolutePath().normalize();
            if (reference.kind() == CodeDocumentRef.Kind.FILE && !wanted.startsWith(base))
                return false;
            if (reference.kind() == CodeDocumentRef.Kind.FILE && Files.exists(wanted)) {
                try {
                    if (!wanted.toRealPath().startsWith(base.toRealPath())) return false;
                } catch (IOException unavailable) {
                    return false;
                }
            }
            return sameFile(wanted, Path.of(source.path()));
        } catch (InvalidPathException invalid) {
            return false;
        }
    }

    private static boolean sameFile(Path first, Path second) {
        if (first.toAbsolutePath().normalize().equals(second.toAbsolutePath().normalize()))
            return true;
        try {
            return Files.isSameFile(first, second);
        } catch (IOException unavailable) {
            return false;
        }
    }
}
