package p.studio.app.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import p.studio.api.automation.*;
import p.studio.api.project.ProjectReference;
import p.studio.api.values.ValueMaps;
import p.studio.compiler.messages.BuildingIssueSink;
import p.studio.compiler.utilities.PrometeuManifestUtils;
import p.studio.core.runtime.GuestTestSupport;

/**
 * Application persistence only: common manifest resolution, owned run media and shared evidence.
 */
public final class GuestTestSupportAdapter implements GuestTestSupport {
    private final ObjectMapper mapper;
    private final EvidenceStore evidence;
    private final EvidenceStore.Codec pixels;

    public GuestTestSupportAdapter(
            ObjectMapper mapper, EvidenceStore evidence, EvidenceStore.Codec pixels) {
        this.mapper = mapper;
        this.evidence = evidence;
        this.pixels = pixels;
    }

    @Override
    public GuestTests.Catalog targets(ProjectReference project) {
        return catalog(manifest(project));
    }

    private p.studio.compiler.models.PrometeuManifest manifest(ProjectReference project) {
        try {
            var root = project.rootPath().toRealPath();
            var issues = BuildingIssueSink.empty();
            return PrometeuManifestUtils.buildManifest(
                            root, root.resolve("prometeu.json").toRealPath(), issues)
                    .orElseThrow(() ->
                            new IllegalArgumentException(
                                    "Invalid project manifest/testTargets: " + issues));
        } catch (java.io.IOException failure) {
            throw new IllegalArgumentException("Cannot read project test targets", failure);
        }
    }

    private static GuestTests.Catalog catalog(p.studio.compiler.models.PrometeuManifest manifest) {
        return new GuestTests.Catalog(
                manifest.testTargets().schemaVersion(),
                manifest.testTargets().targets().stream()
                        .map(t ->
                                new GuestTests.Target(
                                        t.id(),
                                        t.entrypoint(),
                                        t.sourceRoots(),
                                        t.supportRoots(),
                                        t.exclusions(),
                                        t.cases(),
                                        t.logTag()))
                        .toList());
    }

    @Override
    public GuestTests.Target targetAtBuild(
            ProjectReference project,
            p.studio.api.shipper.ShipperPrepareResult build,
            String targetId)
            throws Exception {
        var manifest = manifest(project);
        Object hashes = build.context().get("configurationSha256");
        Object expected =
                hashes instanceof Map<?, ?> map
                        ? map.get(
                                project.rootPath().toRealPath().resolve("prometeu.json").toString())
                        : null;
        if (!manifest.manifestSha256().equals(expected))
            throw new IllegalArgumentException(
                    "Project test catalog changed since the immutable build");
        return catalog(manifest).targets().stream()
                .filter(target -> target.id().equals(targetId))
                .findFirst()
                .orElseThrow(
                        () -> new IllegalArgumentException("Built target catalog is unavailable"));
    }

    @Override
    public Map<String, Object> media(
            ProjectReference project, String runId, GuestTestTools.Request request)
            throws Exception {
        Path directory = directory(project.rootPath(), runId);
        Files.createDirectory(directory);
        var descriptor = new LinkedHashMap<String, Object>();
        descriptor.put("runId", runId);
        descriptor.put("media", request.media().name());
        descriptor.put("reopenRunId", request.reopenRunId());
        Map<String, Object> options;
        if (request.media() == GuestTestTools.Media.memory_fresh) {
            // A cartridge without memcard_slots has no card namespace or boot choice.
            // A new process already guarantees fresh RAM; never invent a card declaration.
            descriptor.put("memcardApplicable", project.memcardSlots() != null);
            options =
                    project.memcardSlots() == null
                            ? Map.of()
                            : Map.of("memcardChoice", "memory_fresh");
        } else {
            if (project.memcardSlots() == null)
                throw new IllegalArgumentException(
                        "Disposable card requires declared memcard_slots");
            Path image;
            if (request.media() == GuestTestTools.Media.disposable_create)
                image = directory.resolve("memcard.pmc");
            else {
                Path owner = directory(project.rootPath(), request.reopenRunId());
                var original = mapper.readTree(owner.resolve("media.json").toFile());
                if (!original.path("runId").asText().equals(request.reopenRunId())
                        || !original.path("media").asText().equals("disposable_create"))
                    throw new IllegalArgumentException(
                            "Reopen requires a prior owned disposable-create image");
                image = owner.resolve("memcard.pmc");
                if (Files.isSymbolicLink(image)
                        || !Files.isRegularFile(image)
                        || !image.toRealPath().startsWith(owner.toRealPath()))
                    throw new IllegalArgumentException(
                            "Owned test image unavailable or outside its run");
            }
            descriptor.put("image", image.toString());
            options =
                    Map.of(
                            "memcardChoice",
                            "persistent",
                            "memcard",
                            Map.of(
                                    "path",
                                    image.toString(),
                                    "action",
                                    request.media() == GuestTestTools.Media.disposable_create
                                            ? "create"
                                            : "open",
                                    "access",
                                    "read_write"));
        }
        atomic(directory.resolve("media.json"), descriptor);
        return options;
    }

    @Override
    public String applicationId(p.studio.api.shipper.ShipperPrepareResult build) throws Exception {
        var manifest = mapper.readTree(build.manifestPath().toFile());
        return new p.studio.identity.TitleIdentity(
                        manifest.path("app_id").textValue(),
                        manifest.path("identity_sha256").textValue())
                .appId();
    }

    @Override
    public void completed(ProjectReference project, String runId, GuestTests.RunResult result)
            throws Exception {
        Path directory = directory(project.rootPath(), runId);
        Files.createDirectories(directory);
        atomic(directory.resolve("result.json"), result);
    }

    private Path directory(Path project, String runId) throws Exception {
        UUID.fromString(runId);
        Path root = project.toRealPath();
        Path parent = root.resolve(".studio/test-runs");
        Path ancestor = parent;
        while (!Files.exists(ancestor)) ancestor = ancestor.getParent();
        if (!ancestor.toRealPath().startsWith(root))
            throw new IllegalArgumentException("Test storage escapes project scope");
        Files.createDirectories(parent);
        if (!parent.toRealPath().startsWith(root))
            throw new IllegalArgumentException("Test storage escapes project scope");
        Path directory = parent.resolve(runId);
        if (Files.exists(directory)
                && (Files.isSymbolicLink(directory)
                        || !directory.toRealPath().startsWith(parent.toRealPath())))
            throw new IllegalArgumentException("Test run directory escapes storage scope");
        return directory;
    }

    private void atomic(Path target, Object value) throws Exception {
        byte[] bytes = mapper.writeValueAsBytes(value);
        Path temporary = target.resolveSibling(".staging-" + UUID.randomUUID());
        try {
            try (var channel =
                    FileChannel.open(
                            temporary, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                var buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            Files.move(
                    temporary,
                    target,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    @Override
    public boolean admitsCheckpoint(Path root, String id) {
        return evidence.list(root).stream()
                .flatMap(p -> p.artifacts().stream())
                .anyMatch(a -> a.id().equals(id));
    }

    @Override
    public String retainCapture(
            Path root, String runId, String operationId, String requestId, CanonicalCapture capture)
            throws Exception {
        var decoded = pixels.decode(capture.png());
        if (decoded.width() != capture.width() || decoded.height() != capture.height())
            throw new IllegalArgumentException("Capture metadata mismatch");
        String publication = UUID.randomUUID().toString(), id = UUID.randomUUID().toString();
        var provenance =
                ValueMaps.fields(
                        "origin",
                        "runtime",
                        "projectRoot",
                        root.toString(),
                        "runId",
                        runId,
                        "operationId",
                        operationId,
                        "clientRequestId",
                        requestId,
                        "buildId",
                        capture.buildId(),
                        "sessionId",
                        capture.sessionId(),
                        "logicalFrameIndex",
                        capture.logicalFrameIndex(),
                        "frameId",
                        capture.frameId());
        var artifact =
                new Evidence.Artifact(
                        id,
                        publication,
                        HexFormat.of()
                                .formatHex(
                                        MessageDigest.getInstance("SHA-256").digest(capture.png())),
                        capture.png().length,
                        "image/png",
                        capture.width(),
                        capture.height(),
                        provenance);
        evidence.publish(
                root,
                new Evidence.Publication(
                        publication,
                        "guest-test-capture:" + runId,
                        "guest-test:" + runId,
                        root.toString(),
                        Instant.now().toString(),
                        List.of(artifact),
                        null,
                        null),
                List.of(new Evidence.Blob(artifact, capture.png())));
        return id;
    }
}
