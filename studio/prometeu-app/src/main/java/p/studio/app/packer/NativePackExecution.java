package p.studio.app.packer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import p.packer.PackerWorkspaceService;
import p.packer.dtos.PackerDiagnosticDTO;
import p.packer.dtos.PackerEmittedArtifactDTO;
import p.packer.dtos.PackerPackExecutionSummaryDTO;
import p.packer.messages.PackWorkspaceRequest;
import p.packer.messages.PackWorkspaceResult;
import p.packer.messages.PackerOperationStatus;
import p.packer.messages.PackerProjectContext;
import p.packer.messages.PublishWorkspaceFilesRequest;
import p.packer.messages.ValidatePackWorkspaceRequest;
import p.packer.messages.diagnostics.PackerDiagnosticCategory;
import p.packer.messages.diagnostics.PackerDiagnosticSeverity;
import p.studio.api.preferences.RuntimeSettingsStore;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.core.assets.PackExecution;

/** Invokes the Packer bundled with the configured Prometeu installation. */
public final class NativePackExecution implements PackExecution {
    private static final List<String> ARTIFACTS =
            List.of("assets.pa", "asset_table.json", "preload.json", "asset_table_metadata.json");
    private final RuntimeSettingsStore settings;
    private final ObjectMapper json;
    private final PackerWorkspaceService workspace;

    public NativePackExecution(
            RuntimeSettingsStore settings, ObjectMapper json, PackerWorkspaceService workspace) {
        this.settings = Objects.requireNonNull(settings);
        this.json = Objects.requireNonNull(json);
        this.workspace = Objects.requireNonNull(workspace);
    }

    @Override
    public PackWorkspaceResult pack(PackWorkspaceRequest request, ProjectLocalStudioSetup setup) {
        return pack(request, setup, null);
    }

    @Override
    public PackWorkspaceResult pack(
            PackWorkspaceRequest request,
            ProjectLocalStudioSetup setup,
            java.util.Map<Path, String> capturedScenes) {
        var captured = capturedScenes == null ? null : java.util.Map.copyOf(capturedScenes);
        return workspace.withProject(request.project(), () -> packLocked(request, setup, captured));
    }

    private PackWorkspaceResult packLocked(
            PackWorkspaceRequest request,
            ProjectLocalStudioSetup setup,
            java.util.Map<Path, String> capturedScenes) {
        long start = System.nanoTime();
        Path snapshot = null;
        try {
            var validation =
                    workspace.validatePackWorkspace(
                            new ValidatePackWorkspaceRequest(
                                    request.project(), request.soundDecodedByteLimit()));
            if (validation.status() != PackerOperationStatus.SUCCESS || !validation.canPack()) {
                var diagnostics =
                        validation.assets().stream()
                                .flatMap(asset -> asset.diagnostics().stream())
                                .toList();
                return new PackWorkspaceResult(
                        validation.status() == PackerOperationStatus.SUCCESS
                                ? PackerOperationStatus.PARTIAL
                                : validation.status(),
                        validation.summary(),
                        new PackerPackExecutionSummaryDTO(
                                "assets.pa", 0, elapsed(start), List.of()),
                        diagnostics);
            }
            Path original = request.project().rootPath();
            var before = inputFiles(original, capturedScenes != null);
            snapshot = Files.createTempDirectory("prometeu-pack-snapshot-").toRealPath();
            for (var entry : before.entrySet()) {
                Path source = original.resolve(entry.getKey()),
                        destination = snapshot.resolve(entry.getKey());
                Files.createDirectories(destination.getParent());
                Files.copy(source, destination);
            }
            if (!before.equals(inputFiles(original, capturedScenes != null))
                    || !before.equals(inputFiles(snapshot, capturedScenes != null)))
                throw new IOException(
                        "Project asset inputs changed while capturing the pack snapshot");
            if (capturedScenes != null) {
                var existing = snapshot.resolve("scenes");
                if (Files.exists(existing))
                    try (var paths = Files.walk(existing)) {
                        for (var path : paths.sorted(java.util.Comparator.reverseOrder()).toList())
                            Files.delete(path);
                    }
                for (var entry : capturedScenes.entrySet()) {
                    var path = entry.getKey();
                    if (path.isAbsolute()
                            || path.getNameCount() != 2
                            || !path.getName(0).toString().equals("scenes")
                            || !path.getFileName().toString().endsWith(".json")
                            || path.getFileName().toString().startsWith("."))
                        throw new IOException("Invalid captured Scene path: " + path);
                    var destination = snapshot.resolve(path);
                    Files.createDirectories(destination.getParent());
                    Files.writeString(destination, entry.getValue());
                }
            }
            // Derived maps exist only inside this immutable pack snapshot. Bound the
            // in-memory JSON staging to a fraction of the available JVM heap.
            long maxMapCells = Math.max(1L, Runtime.getRuntime().maxMemory() / 2048L);
            Path capturedSnapshot = snapshot;
            p.studio.core.project.SceneTilemapCatalog.writeSnapshotFiles(
                    snapshot,
                    maxMapCells,
                    (path, content) -> {
                        try {
                            var destination = capturedSnapshot.resolve(path).normalize();
                            if (!destination.startsWith(capturedSnapshot))
                                throw new IOException("Generated asset escapes snapshot");
                            Files.createDirectories(destination.getParent());
                            Files.write(destination, content);
                        } catch (IOException failure) {
                            throw new java.io.UncheckedIOException(failure);
                        }
                    });
            Path output =
                    request.outputDirectory() == null
                            ? original.resolve("build")
                            : request.outputDirectory();
            Path stagedOutput = snapshot.resolve("build");
            var stagedRequest =
                    new PackWorkspaceRequest(
                            new PackerProjectContext(request.project().projectId(), snapshot),
                            stagedOutput,
                            request.capacity(),
                            request.soundDecodedByteLimit());
            var result = invoke(stagedRequest, setup);
            Path snapshotRoot = snapshot;
            var diagnostics =
                    result.diagnostics().stream()
                            .map(d -> remap(d, snapshotRoot, original))
                            .toList();
            if (result.status() != PackerOperationStatus.SUCCESS)
                return new PackWorkspaceResult(
                        result.status(),
                        result.summary().replace(snapshot.toString(), original.toString()),
                        result.result(),
                        diagnostics);
            if (Thread.currentThread().isInterrupted())
                throw new CancellationException("Native pack cancelled");
            var edits = new ArrayList<PublishWorkspaceFilesRequest.Edit>();
            var artifacts = new ArrayList<PackerEmittedArtifactDTO>();
            for (String name : ARTIFACTS) {
                Path destination = output.resolve(name);
                byte[] bytes = Files.readAllBytes(stagedOutput.resolve(name));
                edits.add(
                        new PublishWorkspaceFilesRequest.Edit(
                                original.relativize(destination).toString(),
                                Files.exists(destination)
                                        ? digest(Files.readAllBytes(destination))
                                        : null,
                                bytes));
                artifacts.add(
                        new PackerEmittedArtifactDTO(
                                name, destination, name.equals("assets.pa"), bytes.length));
            }
            workspace.publishWorkspaceFiles(
                    new PublishWorkspaceFilesRequest(
                            request.project(), UUID.randomUUID().toString(), edits));
            return new PackWorkspaceResult(
                    result.status(),
                    result.summary(),
                    new PackerPackExecutionSummaryDTO(
                            "assets.pa",
                            result.result().packedAssetCount(),
                            elapsed(start),
                            artifacts),
                    diagnostics);
        } catch (CancellationException cancelled) {
            throw cancelled;
        } catch (Exception failure) {
            return failed(failure, start);
        } finally {
            if (snapshot != null)
                try (var paths = Files.walk(snapshot)) {
                    for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList())
                        Files.deleteIfExists(path);
                } catch (IOException ignored) {
                }
        }
    }

    private PackWorkspaceResult invoke(
            PackWorkspaceRequest request, ProjectLocalStudioSetup setup) {
        long start = System.nanoTime();
        try {
            String installation =
                    settings.resolve(setup == null ? null : setup.prometeuRuntimePath());
            String executableName =
                    System.getProperty("os.name").startsWith("Windows")
                            ? "prometeu.exe"
                            : "prometeu";
            Path executable =
                    Path.of(installation).resolve(executableName).toAbsolutePath().normalize();
            if (!Files.isRegularFile(executable) || !Files.isExecutable(executable))
                throw new IOException("Runtime CLI not found: " + executable);
            Path output =
                    request.outputDirectory() == null
                            ? request.project().rootPath().resolve("build")
                            : request.outputDirectory();
            var command =
                    new ArrayList<>(
                            List.of(
                                    executable.toString(),
                                    "pack",
                                    "--project",
                                    request.project().rootPath().toString(),
                                    "--output",
                                    output.toString()));
            if (request.capacity() != null) {
                var capacity = request.capacity();
                command.addAll(
                        List.of(
                                "--capacity-profile",
                                capacity.profileId(),
                                "--capacity-executable-sha256",
                                capacity.executableSha256()));
                new TreeMap<>(capacity.limits())
                        .forEach((type, count) ->
                                command.addAll(List.of("--capacity-limit", type + "=" + count)));
            }
            if (request.soundDecodedByteLimit() != null)
                command.addAll(
                        List.of(
                                "--sound-decoded-byte-limit",
                                request.soundDecodedByteLimit().toString()));
            p.infra.process.ProcessExecutor.Result process;
            try {
                process =
                        p.infra.process.ProcessExecutor.execute(
                                new p.infra.process.ProcessExecutor.Request(
                                        executable,
                                        command.subList(1, command.size()),
                                        null,
                                        java.util.Map.of(),
                                        java.time.Duration.ofMinutes(2),
                                        4 * 1024 * 1024));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new CancellationException("Native pack cancelled");
            }
            int exit = process.exitCode();
            if (process.stdout().truncated())
                throw new IOException("Native pack report exceeded capture limit");
            String report = process.stdout().text();
            String error =
                    process.stderr().text().trim()
                            + (process.stderr().truncated() ? " [stderr truncated]" : "");
            if (report.isBlank())
                throw new IOException(
                        "Native pack exited "
                                + exit
                                + (error.isBlank() ? " without a report" : ": " + error));
            JsonNode result = json.readTree(report);
            if (result == null || !result.isObject())
                throw new IOException("Native pack returned an invalid report");
            PackerOperationStatus status =
                    PackerOperationStatus.valueOf(result.path("status").asText());
            if (exit != 0 && status == PackerOperationStatus.SUCCESS)
                throw new IOException("Native pack reported success but exited " + exit);
            String summary = result.path("summary").asText("");
            if (summary.isBlank()) throw new IOException("Native pack report has no summary");
            var diagnostics = new ArrayList<PackerDiagnosticDTO>();
            for (var item : result.path("diagnostics")) {
                var context = new LinkedHashMap<String, Object>();
                if (item.path("context").isObject())
                    item.path("context")
                            .fields()
                            .forEachRemaining(e ->
                                    context.put(
                                            e.getKey(),
                                            json.convertValue(e.getValue(), Object.class)));
                String evidence = item.path("evidencePath").asText("");
                diagnostics.add(
                        new PackerDiagnosticDTO(
                                PackerDiagnosticSeverity.valueOf(
                                        item.path("severity").asText("ERROR")),
                                PackerDiagnosticCategory.valueOf(
                                        item.path("category").asText("BUILD")),
                                item.path("message").asText(),
                                evidence.isBlank() ? null : Path.of(evidence),
                                item.path("blocking").asBoolean(true),
                                item.path("code").isTextual()
                                        ? item.path("code").textValue()
                                        : null,
                                context));
            }
            var artifacts = new ArrayList<PackerEmittedArtifactDTO>();
            if (status == PackerOperationStatus.SUCCESS)
                for (String name : ARTIFACTS) {
                    Path path = output.resolve(name);
                    if (!Files.isRegularFile(path))
                        throw new IOException("Native pack did not publish " + path);
                    artifacts.add(
                            new PackerEmittedArtifactDTO(
                                    name, path, name.equals("assets.pa"), Files.size(path)));
                }
            return new PackWorkspaceResult(
                    status,
                    summary,
                    new PackerPackExecutionSummaryDTO(
                            "assets.pa",
                            result.path("packedAssetCount").asInt(0),
                            elapsed(start),
                            artifacts),
                    diagnostics);
        } catch (CancellationException cancelled) {
            throw cancelled;
        } catch (Exception failure) {
            return failed(failure, start);
        }
    }

    private static PackWorkspaceResult failed(Exception failure, long start) {
        String message =
                Objects.requireNonNullElse(
                        failure.getMessage(), failure.getClass().getSimpleName());
        var diagnostic =
                new PackerDiagnosticDTO(
                        PackerDiagnosticSeverity.ERROR,
                        PackerDiagnosticCategory.BUILD,
                        message,
                        null,
                        true,
                        "PACKER_NATIVE_FAILURE",
                        java.util.Map.of("failureKind", "infrastructure-failure"));
        return new PackWorkspaceResult(
                PackerOperationStatus.FAILED,
                message,
                new PackerPackExecutionSummaryDTO("assets.pa", 0, elapsed(start), List.of()),
                List.of(diagnostic));
    }

    private static java.util.SortedMap<Path, String> inputFiles(Path root, boolean skipScenes)
            throws IOException {
        var files = new TreeMap<Path, String>();
        Path projectReal = root.toRealPath();
        for (String name : List.of("assets", "sources", "scenes", "prometeu.json")) {
            if (skipScenes && name.equals("scenes")) continue;
            Path input = root.resolve(name);
            if (!Files.exists(input, java.nio.file.LinkOption.NOFOLLOW_LINKS)) continue;
            Path boundary = input.toRealPath();
            if (!boundary.startsWith(projectReal))
                throw new IOException("Pack input escapes project: " + input);
            try (var paths = Files.walk(input, java.nio.file.FileVisitOption.FOLLOW_LINKS)) {
                for (Path path : paths.toList()) {
                    if (Files.isSymbolicLink(path) && !Files.exists(path)) continue;
                    if (!path.toRealPath().startsWith(boundary))
                        throw new IOException("Pack input escapes its authorized root: " + path);
                    if (Files.isRegularFile(path))
                        files.put(root.relativize(path), digest(Files.readAllBytes(path)));
                }
            }
        }
        return files;
    }

    private static String digest(byte[] bytes) {
        try {
            return java.util.HexFormat.of()
                    .formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static PackerDiagnosticDTO remap(
            PackerDiagnosticDTO diagnostic, Path snapshot, Path original) {
        Path evidence = diagnostic.evidencePath();
        if (evidence != null && evidence.startsWith(snapshot))
            evidence = original.resolve(snapshot.relativize(evidence));
        return new PackerDiagnosticDTO(
                diagnostic.severity(),
                diagnostic.category(),
                diagnostic.message().replace(snapshot.toString(), original.toString()),
                evidence,
                diagnostic.blocking(),
                diagnostic.code(),
                remapMap(diagnostic.context(), snapshot, original));
    }

    private static java.util.Map<String, Object> remapMap(
            java.util.Map<String, Object> values, Path snapshot, Path original) {
        var result = new LinkedHashMap<String, Object>();
        values.forEach((key, value) -> result.put(key, remapValue(value, snapshot, original)));
        return result;
    }

    private static Object remapValue(Object value, Path snapshot, Path original) {
        if (value instanceof String text)
            return text.replace(snapshot.toString(), original.toString());
        if (value instanceof java.util.Map<?, ?> map) {
            var result = new LinkedHashMap<String, Object>();
            map.forEach((key, nested) ->
                    result.put(String.valueOf(key), remapValue(nested, snapshot, original)));
            return result;
        }
        if (value instanceof List<?> list)
            return list.stream().map(item -> remapValue(item, snapshot, original)).toList();
        return value;
    }

    private static long elapsed(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }
}
