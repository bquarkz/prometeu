package p.studio.core.execution;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.execution.DebugBreakpointBinding.Status;
import p.studio.api.execution.ExecutionSources;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.project.ProjectLocalStudioState.CodeBreakpoint;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectTarget;
import p.studio.api.runtime.RuntimeLogEntry;
import p.studio.core.runtime.RuntimeConnection;
import p.studio.core.runtime.RuntimeGateway;

final class BreakpointBinderTest {
    @TempDir Path root;

    @Test
    void resolvesProjectSourceThroughAnAliasOfTheProjectRoot() throws Exception {
        var actual = Files.createDirectory(root.resolve("actual"));
        Files.writeString(actual.resolve("main.pbs"), "one\n");
        var alias = Files.createSymbolicLink(root.resolve("alias"), actual);
        String program = "ab".repeat(32), text = "one\n";
        String revision = ExecutionSources.digest(text.getBytes(StandardCharsets.UTF_8));
        var source =
                new ExecutionSources.Source(
                        3,
                        0,
                        actual.resolve("main.pbs").toString(),
                        "main.pbs",
                        "source",
                        revision,
                        text);
        var point =
                new CodeBreakpoint(
                        new CodeDocumentRef(CodeDocumentRef.Kind.FILE, "main.pbs"),
                        revision,
                        1,
                        true);
        RuntimeConnection runtime =
                new RuntimeConnection() {
                    public boolean supportsDebugWire() {
                        return true;
                    }

                    public String verifiedProgramSha256() {
                        return program;
                    }

                    public CompletableFuture<Integer> completion() {
                        return new CompletableFuture<>();
                    }

                    public CompletableFuture<RuntimeConnection.DebugReply> debugMappings(
                            long start, int count) {
                        return CompletableFuture.completedFuture(
                                new RuntimeConnection.Mappings(
                                        0,
                                        16,
                                        List.of(
                                                new RuntimeConnection.Mapping(
                                                        2, new RuntimeConnection.Span(3, 0, 3)))));
                    }

                    public CompletableFuture<RuntimeConnection.DebugReply> debugBreakpoint(
                            long pc, boolean enabled) {
                        return CompletableFuture.completedFuture(
                                new RuntimeConnection.Breakpoint(2, true));
                    }

                    public void close() {}
                };
        var project = new ProjectReference("test", "1", "pbs", 1, ProjectTarget.Game, alias);
        assertEquals(
                Status.CONFIRMED,
                BreakpointBinder.bind(
                                project,
                                "run",
                                new ExecutionSources("build", program, Map.of(3, source)),
                                List.of(point),
                                runtime,
                                (p, s, l) -> runtime,
                                () -> false)
                        .getFirst()
                        .status());
    }

    @Test
    void bindsVerifiedInstalledDependenciesAndGeneratedCaptures() throws Exception {
        String program = "ab".repeat(32),
                text = "one\n",
                revision = ExecutionSources.digest(text.getBytes(StandardCharsets.UTF_8));
        var ref = new CodeDocumentRef(CodeDocumentRef.Kind.INSTALLED, "opaque-installed-id");
        var source =
                new ExecutionSources.Source(
                        3,
                        0,
                        root.resolve("sdk/main.pbs").toString(),
                        "@stdlib/sdk/main.pbs",
                        "sdk",
                        revision,
                        text,
                        ref);
        var capture = new ExecutionSources("build", program, Map.of(3, source));
        var point = new CodeBreakpoint(ref, revision, 1, true);
        RuntimeConnection runtime =
                new RuntimeConnection() {
                    public boolean supportsDebugWire() {
                        return true;
                    }

                    public String verifiedProgramSha256() {
                        return program;
                    }

                    public CompletableFuture<Integer> completion() {
                        return new CompletableFuture<>();
                    }

                    public CompletableFuture<RuntimeConnection.DebugReply> debugMappings(
                            long start, int count) {
                        return CompletableFuture.completedFuture(
                                new RuntimeConnection.Mappings(
                                        0,
                                        16,
                                        List.of(
                                                new RuntimeConnection.Mapping(
                                                        2, new RuntimeConnection.Span(3, 0, 3)))));
                    }

                    public CompletableFuture<RuntimeConnection.DebugReply> debugBreakpoint(
                            long pc, boolean enabled) {
                        return CompletableFuture.completedFuture(
                                new RuntimeConnection.Breakpoint(2, true));
                    }

                    public void close() {}
                };
        var project = new ProjectReference("test", "1", "pbs", 1, ProjectTarget.Game, root);
        RuntimeGateway unavailable = (p, s, l) -> runtime;
        assertEquals(
                Status.SOURCE_UNAVAILABLE,
                BreakpointBinder.bind(
                                project,
                                "run",
                                capture,
                                List.of(point),
                                runtime,
                                unavailable,
                                () -> false)
                        .getFirst()
                        .status());
        RuntimeGateway verified =
                new RuntimeGateway() {
                    public RuntimeConnection start(
                            ProjectReference p,
                            ProjectLocalStudioSetup s,
                            Consumer<RuntimeLogEntry> l) {
                        return runtime;
                    }

                    public Optional<InstalledSourceIdentity> resolveInstalledSource(
                            ProjectReference p, CodeDocumentRef r, BooleanSupplier c) {
                        return Optional.of(
                                new InstalledSourceIdentity(Path.of(source.path()), revision));
                    }
                };
        assertEquals(
                Status.CONFIRMED,
                BreakpointBinder.bind(
                                project,
                                "run",
                                capture,
                                List.of(point),
                                runtime,
                                verified,
                                () -> false)
                        .getFirst()
                        .status());
        var duplicate =
                new ExecutionSources.Source(
                        4,
                        0,
                        source.path(),
                        source.logicalPath(),
                        source.kind(),
                        revision,
                        text,
                        ref);
        assertEquals(
                Status.SOURCE_AMBIGUOUS,
                BreakpointBinder.bind(
                                project,
                                "run",
                                new ExecutionSources(
                                        "build", program, Map.of(3, source, 4, duplicate)),
                                List.of(point),
                                runtime,
                                verified,
                                () -> false)
                        .getFirst()
                        .status());
        assertEquals(
                Status.SOURCE_NOT_CONSUMED,
                BreakpointBinder.bind(
                                project,
                                "run",
                                new ExecutionSources("build", program, Map.of()),
                                List.of(point),
                                runtime,
                                verified,
                                () -> false)
                        .getFirst()
                        .status());
        var generatedRef =
                new CodeDocumentRef(CodeDocumentRef.Kind.GENERATED, "@generated/test.pbs");
        var generated =
                new ExecutionSources.Source(
                        3,
                        0,
                        source.path(),
                        generatedRef.value(),
                        "generated",
                        revision,
                        text,
                        generatedRef);
        assertEquals(
                Status.CONFIRMED,
                BreakpointBinder.bind(
                                project,
                                "run",
                                new ExecutionSources("build", program, Map.of(3, generated)),
                                List.of(new CodeBreakpoint(generatedRef, revision, 1, true)),
                                runtime,
                                unavailable,
                                () -> false)
                        .getFirst()
                        .status());
        var path = Files.writeString(root.resolve("dependency.pbs"), text).toRealPath();
        var dependencyRef = new CodeDocumentRef(CodeDocumentRef.Kind.SOLUTION, path.toString());
        var dependency =
                new ExecutionSources.Source(
                        3,
                        1,
                        path.toString(),
                        "@lib:main.pbs",
                        "dependency",
                        revision,
                        text,
                        dependencyRef);
        var dependencyCapture = new ExecutionSources("build", program, Map.of(3, dependency));
        var dependencyIntent = List.of(new CodeBreakpoint(dependencyRef, revision, 1, true));
        var initialStatus =
                BreakpointBinder.bind(
                                project,
                                "run",
                                dependencyCapture,
                                dependencyIntent,
                                runtime,
                                unavailable,
                                () -> false)
                        .getFirst()
                        .status();
        if (!Set.of("Linux", "Mac OS X").contains(System.getProperty("os.name"))) {
            assertEquals(Status.SOURCE_UNAVAILABLE, initialStatus);
            return;
        }
        assertEquals(Status.CONFIRMED, initialStatus);
        Files.writeString(path, "replacement\n");
        assertEquals(
                Status.SOURCE_CHANGED,
                BreakpointBinder.bind(
                                project,
                                "run",
                                dependencyCapture,
                                dependencyIntent,
                                runtime,
                                unavailable,
                                () -> false)
                        .getFirst()
                        .status());
        var sameBytes = Files.writeString(root.resolve("other.pbs"), text);
        Files.delete(path);
        Files.createSymbolicLink(path, sameBytes);
        assertEquals(
                Status.SOURCE_UNAVAILABLE,
                BreakpointBinder.bind(
                                project,
                                "run",
                                dependencyCapture,
                                dependencyIntent,
                                runtime,
                                unavailable,
                                () -> false)
                        .getFirst()
                        .status());
    }

    @Test
    void bindsOnlyMatchingRevisionAndWaitsForPerPointConfirmation() {
        String program = "ab".repeat(32), text = "one\ntwo\n";
        String revision = ExecutionSources.digest(text.getBytes(StandardCharsets.UTF_8));
        var source =
                new ExecutionSources.Source(
                        3,
                        0,
                        root.resolve("src/main.pbs").toString(),
                        "src/main.pbs",
                        "source",
                        revision,
                        text);
        var capture = new ExecutionSources("build", program, Map.of(3, source));
        var ref = new CodeDocumentRef(CodeDocumentRef.Kind.FILE, "src/main.pbs");
        var enabled = new CodeBreakpoint(ref, revision, 1, true);
        var stale = new CodeBreakpoint(ref, "cd".repeat(32), 2, true);
        var disabled = new CodeBreakpoint(ref, revision, 2, false);
        var calls = new ArrayList<Long>();
        RuntimeConnection runtime =
                new RuntimeConnection() {
                    public boolean supportsDebugWire() {
                        return true;
                    }

                    public String verifiedProgramSha256() {
                        return program;
                    }

                    public CompletableFuture<Integer> completion() {
                        return new CompletableFuture<>();
                    }

                    public CompletableFuture<RuntimeConnection.DebugReply> debugMappings(
                            long start, int count) {
                        return CompletableFuture.completedFuture(
                                new RuntimeConnection.Mappings(
                                        0,
                                        16,
                                        List.of(
                                                new RuntimeConnection.Mapping(
                                                        2, new RuntimeConnection.Span(3, 0, 3)))));
                    }

                    public CompletableFuture<RuntimeConnection.DebugReply> debugBreakpoint(
                            long pc, boolean on) {
                        calls.add(pc);
                        return CompletableFuture.completedFuture(
                                new RuntimeConnection.Breakpoint(pc, true));
                    }

                    public void close() {}
                };
        var project = new ProjectReference("test", "1", "pbs", 1, ProjectTarget.Game, root);
        RuntimeGateway gateway = (p, s, l) -> runtime;
        var results =
                BreakpointBinder.bind(
                        project,
                        "run",
                        capture,
                        List.of(enabled, stale, disabled),
                        runtime,
                        gateway,
                        () -> false);
        assertEquals(
                List.of(Status.CONFIRMED, Status.SOURCE_CHANGED, Status.DISABLED),
                results.stream().map(b -> b.status()).toList());
        assertEquals(List.of(2L), calls);
        assertEquals(2L, results.getFirst().pc());
    }
}
