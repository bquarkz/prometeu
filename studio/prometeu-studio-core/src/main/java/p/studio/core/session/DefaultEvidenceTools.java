package p.studio.core.session;

import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import p.studio.api.automation.*;
import p.studio.api.values.ValueMaps;
import p.studio.core.project.ProjectAccessRegistry;

/** Shared checkpoint service. Mutations use the project's existing authority and worker. */
public final class DefaultEvidenceTools implements EvidenceTools {
    private final ProjectAccessRegistry projects;
    private final TaskTools tasks;
    private final EvidenceStore store;
    private final EvidenceStore.Codec codec;
    private final CheckpointComparison comparison = new CheckpointComparison();

    public DefaultEvidenceTools(
            ProjectAccessRegistry projects,
            TaskTools tasks,
            EvidenceStore store,
            EvidenceStore.Codec codec) {
        this.projects = projects;
        this.tasks = tasks;
        this.store = store;
        this.codec = codec;
    }

    @Override
    public Evidence.Publication persist(
            Path root, String task, String request, OperationLookup lookup) {
        Path project = authorize(root, task, false);
        String key = "persist:" + lookup;
        var prior = prior(project, request, key);
        if (prior != null) return prior;
        // Resolve the immutable original result before starting a new evidence operation.
        var operation = tasks.operation(project, task, lookup);
        if (!operation.workerTerminated())
            throw new AutomationException(
                    AutomationFailure.Code.BUSY, "Original operation worker has not terminated");
        var capture =
                operation.runtimeResult() == null ? null : operation.runtimeResult().capture();
        if (capture == null)
            throw new AutomationException(
                    AutomationFailure.Code.NO_FRAME_AVAILABLE,
                    "Original operation has no retained capture");
        var provenance =
                ValueMaps.fields(
                        "origin",
                        "runtime",
                        "projectRoot",
                        project.toString(),
                        "taskId",
                        task,
                        "operationId",
                        operation.operation().id().value(),
                        "clientRequestId",
                        operation.clientRequestId(),
                        "buildId",
                        capture.buildId(),
                        "sessionId",
                        capture.sessionId(),
                        "logicalFrameIndex",
                        capture.logicalFrameIndex(),
                        "frameId",
                        capture.frameId());
        return mutate(
                project,
                task,
                () ->
                        publishImage(
                                project,
                                request,
                                key,
                                capture.png(),
                                provenance,
                                capture.width(),
                                capture.height()));
    }

    @Override
    public Evidence.Publication importReference(
            Path root, String task, String request, Path source, String grant) {
        Path project = authorize(root, task, task == null);
        return mutate(
                project,
                task,
                () -> {
                    var imported = store.importReference(project, source, grant);
                    var bytes = imported.bytes();
                    String key =
                            "import:"
                                    + source.toAbsolutePath().normalize()
                                    + ":"
                                    + imported.canonicalPath()
                                    + ":"
                                    + grant
                                    + ":"
                                    + sha(bytes);
                    var prior = prior(project, request, key);
                    if (prior != null) return prior;
                    return publishImage(
                            project,
                            request,
                            key,
                            bytes,
                            ValueMaps.fields(
                                    "origin",
                                    "external",
                                    "source",
                                    imported.canonicalPath(),
                                    "selectedPath",
                                    source.toAbsolutePath().normalize().toString(),
                                    "projectRoot",
                                    project.toString(),
                                    "taskId",
                                    task,
                                    "humanSelected",
                                    imported.humanAuthorized()),
                            null,
                            null);
                });
    }

    private Evidence.Publication publishImage(
            Path root,
            String request,
            String key,
            byte[] bytes,
            Map<String, Object> provenance,
            Integer width,
            Integer height) {
        var pixels = codec.decode(bytes);
        if (width != null && (pixels.width() != width || pixels.height() != height))
            throw new IllegalArgumentException("Capture PNG dimensions disagree with metadata");
        String pub = id();
        var artifact = artifact(pub, bytes, pixels, provenance);
        return store.publish(
                root,
                publication(root, pub, request, key, List.of(artifact), null, null),
                List.of(new Evidence.Blob(artifact, bytes)));
    }

    @Override
    public Evidence.Publication compare(
            Path root,
            String task,
            String request,
            String expectedId,
            String actualId,
            Evidence.Parameters parameters) {
        Path project = authorize(root, task, task == null);
        String key = "compare:" + expectedId + ":" + actualId + ":" + parameters;
        var prior = prior(project, request, key);
        if (prior != null) return prior;
        return mutate(
                project,
                task,
                () -> {
                    var expected = find(project, expectedId);
                    var actual = find(project, actualId);
                    var result =
                            comparison.compare(
                                    codec.decode(store.image(project, expectedId)),
                                    codec.decode(store.image(project, actualId)),
                                    parameters);
                    byte[] diff = codec.encode(result.diff());
                    String pub = id();
                    var artifact =
                            artifact(
                                    pub,
                                    diff,
                                    result.diff(),
                                    ValueMaps.fields(
                                            "origin",
                                            "comparison-diff",
                                            "projectRoot",
                                            project.toString(),
                                            "expectedId",
                                            expectedId,
                                            "actualId",
                                            actualId,
                                            "taskId",
                                            task));
                    var report =
                            new Evidence.Report(
                                    id(),
                                    expectedId,
                                    actualId,
                                    artifact.id(),
                                    expected.sha256(),
                                    actual.sha256(),
                                    result.parameters(),
                                    result.verdict(),
                                    result.comparedPixels(),
                                    result.differentPixels(),
                                    result.maximumChannelError(),
                                    result.boundingBox());
                    return store.publish(
                            project,
                            publication(
                                    project, pub, request, key, List.of(artifact), report, null),
                            List.of(new Evidence.Blob(artifact, diff)));
                });
    }

    @Override
    public List<Evidence.Publication> list(Path root, String task) {
        return store.list(authorize(root, task, false)).stream()
                .sorted(Comparator.comparing(Evidence.Publication::createdAt))
                .toList();
    }

    @Override
    public Evidence.View metadata(Path root, String task, String artifactId) {
        var project = authorize(root, task, false);
        var artifact = find(project, artifactId);
        var current = projects.requireAutomation(project).snapshot();
        var capture = current.capture();
        var p = artifact.provenance();
        boolean stale =
                "runtime".equals(p.get("origin"))
                        && (current.stale()
                                || capture == null
                                || !Objects.equals(capture.buildId(), p.get("buildId"))
                                || !Objects.equals(capture.sessionId(), p.get("sessionId"))
                                || !capture.logicalFrameIndex()
                                        .toString()
                                        .equals(String.valueOf(p.get("logicalFrameIndex")))
                                || !capture.frameId()
                                        .toString()
                                        .equals(String.valueOf(p.get("frameId"))));
        return new Evidence.View(artifact, stale);
    }

    @Override
    public Evidence.Read read(Path root, String task, String artifactId, long offset, int length) {
        return store.read(authorize(root, task, false), artifactId, offset, length);
    }

    @Override
    public byte[] image(Path root, String task, String artifactId) {
        return store.image(authorize(root, task, false), artifactId);
    }

    @Override
    public Evidence.Pixels pixels(Path root, String task, String artifactId) {
        return codec.decode(image(root, task, artifactId));
    }

    @Override
    public void delete(Path root, String task, String publicationId) {
        var project = authorize(root, task, task == null);
        mutate(
                project,
                task,
                () -> {
                    store.delete(project, publicationId);
                    return Boolean.TRUE;
                });
    }

    @Override
    public String authorizeReference(Path root, Path source) {
        Path project = projects.requireOpenRoot(root);
        try (var lease = projects.enterManual(project)) {
            return store.authorizeReference(project, source);
        }
    }

    @Override
    public Evidence.Publication approveBaseline(
            Path root, String artifactId, String previousRevision) {
        Path project = projects.requireOpenRoot(root);
        try (var lease = projects.enterManual(project)) {
            var artifact = find(project, artifactId);
            String pub = id();
            var baseline =
                    new Evidence.Baseline(
                            id(),
                            previousRevision,
                            artifactId,
                            artifact.provenance(),
                            Instant.now().toString());
            return store.publish(
                    project,
                    publication(
                            project,
                            pub,
                            "human-review:" + id(),
                            "baseline:" + artifactId,
                            List.of(),
                            null,
                            baseline),
                    List.of());
        }
    }

    private Path authorize(Path root, String task, boolean mutation) {
        Path project = projects.requireOpenRoot(root);
        var session = projects.requireAutomation(project);
        synchronized (session) {
            var snapshot = session.snapshot();
            if (snapshot.closed()) throw new ControlDeniedException(ControlResult.Status.CLOSED);
            if (task != null
                    && (snapshot.state() != ControlState.AGENT_WORKING
                            || snapshot.task() == null
                            || !snapshot.task().value().equals(task)))
                throw new ControlDeniedException(ControlResult.Status.INVALID_TASK);
            // Local read-only human inspection remains available during an agent grant.
            if (task == null && mutation) try (var ignored = projects.enterManual(project)) {}
        }
        return project;
    }

    private <T> T mutate(Path project, String task, Supplier<T> work) {
        if (task == null)
            try (var lease = projects.enterManual(project)) {
                return work.get();
            }
        var session = projects.requireAutomation(project);
        var value = new AtomicReference<T>();
        final p.studio.api.operation.OperationHandle<AutomationOutcome> handle;
        synchronized (session) {
            authorize(project, task, true);
            var identity = session.snapshot().task();
            handle =
                    session.submit(
                            identity,
                            "Visual evidence",
                            () -> {
                                value.set(work.get());
                                return new AutomationOutcome(
                                        AutomationOutcome.Kind.SUCCEEDED, 0, 0, List.of(), null);
                            });
        }
        try {
            handle.completion().toCompletableFuture().get();
            handle.termination().toCompletableFuture().get();
            authorize(project, task, false);
            return value.get();
        } catch (InterruptedException e) {
            handle.cancel();
            Thread.currentThread().interrupt();
            throw new CancellationException(
                    "Evidence request interrupted; query request identity before retrying");
        } catch (ExecutionException e) {
            handle.termination().toCompletableFuture().join();
            authorize(project, task, false);
            if (e.getCause() instanceof RuntimeException cause) throw cause;
            throw new AutomationException(
                    AutomationFailure.Code.INFRASTRUCTURE_FAILURE, "Evidence operation failed");
        }
    }

    private Evidence.Artifact find(Path root, String id) {
        return store.list(root).stream()
                .flatMap(p -> p.artifacts().stream())
                .filter(a -> a.id().equals(id))
                .findFirst()
                .orElseThrow(() ->
                        new AutomationException(
                                AutomationFailure.Code.REFERENCE_NOT_FOUND,
                                "Evidence not found in this project"));
    }

    private Evidence.Publication prior(Path root, String request, String key) {
        if (request == null || request.isBlank() || request.length() > 256)
            throw new IllegalArgumentException("Bounded clientRequestId required");
        var result =
                store.list(root).stream()
                        .filter(p -> p.requestId().equals(request))
                        .findFirst()
                        .orElse(null);
        if (result != null && !result.parameterKey().equals(fingerprint(key)))
            throw new AutomationException(
                    AutomationFailure.Code.CLIENT_REQUEST_CONFLICT,
                    "Evidence request parameters changed");
        return result;
    }

    private static Evidence.Publication publication(
            Path root,
            String pub,
            String request,
            String key,
            List<Evidence.Artifact> artifacts,
            Evidence.Report report,
            Evidence.Baseline baseline) {
        return new Evidence.Publication(
                pub,
                request,
                fingerprint(key),
                root.toString(),
                Instant.now().toString(),
                artifacts,
                report,
                baseline);
    }

    private static Evidence.Artifact artifact(
            String pub, byte[] bytes, Evidence.Pixels pixels, Map<String, Object> provenance) {
        return new Evidence.Artifact(
                id(),
                pub,
                sha(bytes),
                bytes.length,
                "image/png",
                pixels.width(),
                pixels.height(),
                provenance);
    }

    private static String id() {
        return UUID.randomUUID().toString();
    }

    private static String fingerprint(String key) {
        return sha(key.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static String sha(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
