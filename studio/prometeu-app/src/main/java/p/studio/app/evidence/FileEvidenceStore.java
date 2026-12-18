package p.studio.app.evidence;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import p.studio.api.automation.*;

/** Immutable transaction directories; the atomic directory move is the only publication point. */
public final class FileEvidenceStore implements EvidenceStore {
    private static final Map<Path, Object> MONITORS = new ConcurrentHashMap<>();

    private record Grant(Path project, Path source) {}

    private final Map<String, Grant> grants = new ConcurrentHashMap<>();
    private final ObjectMapper mapper;
    private final long quota;

    public FileEvidenceStore(ObjectMapper mapper) {
        this(mapper, Long.getLong("prometeu.evidence.quotaBytes", Evidence.DEFAULT_QUOTA));
    }

    public FileEvidenceStore(ObjectMapper mapper, long quota) {
        if (quota < 0) throw new IllegalArgumentException("Negative evidence quota");
        this.mapper = mapper;
        this.quota = quota;
    }

    public static String sha(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private Path directory(Path root) throws IOException {
        Path canonical = root.toRealPath();
        Path studio = canonical.resolve(".studio");
        Files.createDirectories(studio);
        if (Files.isSymbolicLink(studio) || !studio.toRealPath().startsWith(canonical))
            throw denied("Studio state path escapes project");
        Path evidence = studio.resolve("evidence");
        Files.createDirectories(evidence);
        if (Files.isSymbolicLink(evidence) || !evidence.toRealPath().startsWith(canonical))
            throw denied("Evidence path escapes project");
        return evidence;
    }

    private <T> T locked(Path root, Work<T> work) {
        try {
            Path dir = directory(root);
            synchronized (MONITORS.computeIfAbsent(dir, k -> new Object())) {
                Path lock = dir.resolve("store.lock");
                if (Files.isSymbolicLink(lock)) throw denied("Invalid evidence lock");
                try (var channel =
                                FileChannel.open(
                                        lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                        var held = channel.lock()) {
                    try (var entries = Files.list(dir)) {
                        for (var stage :
                                entries.filter(p ->
                                                p.getFileName().toString().startsWith("staging-"))
                                        .toList()) {
                            if (Files.isSymbolicLink(stage) || !Files.isDirectory(stage))
                                throw denied("Invalid evidence staging");
                            removeStage(stage);
                        }
                    }
                    return work.run(dir);
                }
            }
        } catch (IOException e) {
            throw storage("Evidence storage unavailable", e);
        }
    }

    @FunctionalInterface
    private interface Work<T> {
        T run(Path directory) throws IOException;
    }

    public List<Evidence.Publication> list(Path root) {
        return locked(root, dir -> scan(root, dir));
    }

    private List<Evidence.Publication> scan(Path root, Path dir) throws IOException {
        var result = new ArrayList<Evidence.Publication>();
        try (var entries = Files.list(dir)) {
            for (Path p :
                    entries.filter(f -> f.getFileName().toString().startsWith("pub-"))
                            .sorted()
                            .toList()) {
                if (Files.isSymbolicLink(p) || !Files.isDirectory(p))
                    throw denied("Invalid evidence publication");
                var publication =
                        mapper.readValue(
                                boundedFile(p.resolve("publication.json"), 4 * 1024 * 1024),
                                Evidence.Publication.class);
                if (!publication.projectRoot().equals(root.toRealPath().toString())
                        || !p.getFileName().toString().equals("pub-" + id(publication.id())))
                    throw denied("Publication belongs to another project");
                result.add(publication);
            }
        }
        return List.copyOf(result);
    }

    public Evidence.Publication publish(
            Path root, Evidence.Publication publication, List<Evidence.Blob> objects) {
        return locked(
                root,
                dir -> {
                    var all = scan(root, dir);
                    for (var prior : all)
                        if (prior.requestId().equals(publication.requestId())) {
                            if (!prior.parameterKey().equals(publication.parameterKey()))
                                throw new AutomationException(
                                        AutomationFailure.Code.CLIENT_REQUEST_CONFLICT,
                                        "Evidence request parameters changed");
                            return prior;
                        }
                    if (!publication.projectRoot().equals(root.toRealPath().toString()))
                        throw denied("Wrong evidence project");
                    byte[] metadata = mapper.writeValueAsBytes(publication);
                    long required = metadata.length;
                    if (publication.artifacts().size() != objects.size())
                        throw new IllegalArgumentException("Incomplete publication");
                    var ids = new HashSet<String>();
                    for (var object : objects) {
                        var artifact = object.artifact();
                        var bytes = object.bytes();
                        id(artifact.id());
                        if (!ids.add(artifact.id())
                                || !artifact.publicationId().equals(publication.id())
                                || !publication.artifacts().contains(artifact)
                                || artifact.byteSize() != bytes.length
                                || !artifact.sha256().equals(sha(bytes)))
                            throw new IllegalArgumentException("Invalid evidence object");
                        required = Math.addExact(required, bytes.length);
                    }
                    validateReferences(publication, all);
                    long used = 0;
                    for (var p : all) {
                        used =
                                Math.addExact(
                                        used,
                                        Files.size(
                                                dir.resolve("pub-" + p.id())
                                                        .resolve("publication.json")));
                        for (var a : p.artifacts()) used = Math.addExact(used, a.byteSize());
                    }
                    if (required > quota - used)
                        throw new AutomationException(
                                new AutomationFailure(
                                        AutomationFailure.Code.LIMIT_EXCEEDED,
                                        "Evidence quota exceeded",
                                        Map.of(),
                                        Map.of(
                                                "used",
                                                used,
                                                "required",
                                                required,
                                                "limit",
                                                quota)));
                    Path stage = Files.createTempDirectory(dir, "staging-");
                    try {
                        for (var object : objects)
                            writeDurable(
                                    stage.resolve(id(object.artifact().id()) + ".png"),
                                    object.bytes());
                        writeDurable(stage.resolve("publication.json"), metadata);
                        if (Thread.currentThread().isInterrupted())
                            throw new java.util.concurrent.CancellationException(
                                    "Evidence publication cancelled");
                        Files.move(
                                stage,
                                dir.resolve("pub-" + id(publication.id())),
                                StandardCopyOption.ATOMIC_MOVE);
                        return publication;
                    } finally {
                        if (Files.exists(stage)) removeStage(stage);
                    }
                });
    }

    private void validateReferences(Evidence.Publication p, List<Evidence.Publication> all) {
        var artifacts = new HashSet<String>();
        all.forEach(v -> v.artifacts().forEach(a -> artifacts.add(a.id())));
        p.artifacts().forEach(a -> artifacts.add(a.id()));
        if (p.report() != null
                && (!artifacts.contains(p.report().expectedId())
                        || !artifacts.contains(p.report().actualId())
                        || !artifacts.contains(p.report().diffId()))) throw missing();
        if (p.baseline() != null) {
            if (!artifacts.contains(p.baseline().artifactId())) throw missing();
            // Creation timestamps, not UUID directory ordering, define revision order.
            String current =
                    all.stream()
                            .filter(v -> v.baseline() != null)
                            .max(Comparator.comparing(Evidence.Publication::createdAt))
                            .map(v -> v.baseline().id())
                            .orElse(null);
            if (!Objects.equals(current, p.baseline().previousRevision()))
                throw new AutomationException(
                        AutomationFailure.Code.CLIENT_REQUEST_CONFLICT,
                        "Baseline revision changed");
        }
    }

    private record Located(Evidence.Artifact artifact, Path file) {}

    private Located locate(Path root, Path dir, String artifactId) throws IOException {
        id(artifactId);
        for (var p : scan(root, dir))
            for (var a : p.artifacts())
                if (a.id().equals(artifactId))
                    return new Located(
                            a, dir.resolve("pub-" + id(p.id())).resolve(artifactId + ".png"));
        throw missing();
    }

    public Evidence.Read read(Path root, String artifactId, long offset, int length) {
        if (offset < 0 || length < 0 || length > Evidence.MAX_READ)
            throw new IllegalArgumentException("Invalid bounded evidence range");
        return locked(
                root,
                dir -> {
                    var item = locate(root, dir, artifactId);
                    byte[] bytes = verified(item);
                    if (offset > bytes.length || length > bytes.length - offset)
                        throw new IllegalArgumentException("Evidence range exceeds object");
                    return new Evidence.Read(
                            artifactId,
                            offset,
                            bytes.length,
                            Arrays.copyOfRange(bytes, (int) offset, (int) offset + length));
                });
    }

    public byte[] image(Path root, String artifactId) {
        return locked(root, dir -> verified(locate(root, dir, artifactId)));
    }

    private byte[] verified(Located item) throws IOException {
        byte[] bytes = boundedFile(item.file, 32 * 1024 * 1024);
        if (bytes.length != item.artifact.byteSize() || !sha(bytes).equals(item.artifact.sha256()))
            throw storage("Evidence integrity check failed", null);
        return bytes;
    }

    public Evidence.ImportedReference importReference(Path root, Path source, String humanGrant) {
        try {
            Path canonical = source.toRealPath();
            boolean authorized =
                    new Grant(root.toRealPath(), canonical)
                            .equals(grants.get(humanGrant == null ? "" : humanGrant));
            if (!canonical.startsWith(root.toRealPath()) && !authorized)
                throw denied("Reference requires project scope or explicit human selection");
            return new Evidence.ImportedReference(
                    boundedFile(canonical, 32 * 1024 * 1024), canonical.toString(), authorized);
        } catch (IOException e) {
            throw storage("Reference unavailable", e);
        }
    }

    public String authorizeReference(Path root, Path source) {
        try {
            String grant = UUID.randomUUID().toString();
            grants.put(grant, new Grant(root.toRealPath(), source.toRealPath()));
            return grant;
        } catch (IOException e) {
            throw storage("Reference unavailable", e);
        }
    }

    public void delete(Path root, String publicationId) {
        locked(
                root,
                dir -> {
                    id(publicationId);
                    var all = scan(root, dir);
                    var target =
                            all.stream()
                                    .filter(p -> p.id().equals(publicationId))
                                    .findFirst()
                                    .orElseThrow(FileEvidenceStore::missing);
                    var ids = new HashSet<String>();
                    target.artifacts().forEach(a -> ids.add(a.id()));
                    for (var p : all)
                        if (!p.id().equals(publicationId)) {
                            boolean referenced =
                                    p.report() != null
                                            && (ids.contains(p.report().expectedId())
                                                    || ids.contains(p.report().actualId())
                                                    || ids.contains(p.report().diffId()));
                            referenced |=
                                    p.baseline() != null
                                            && (ids.contains(p.baseline().artifactId())
                                                    || target.baseline() != null
                                                            && Objects.equals(
                                                                    p.baseline().previousRevision(),
                                                                    target.baseline().id()));
                            if (referenced)
                                throw new AutomationException(
                                        AutomationFailure.Code.BUSY,
                                        "Evidence is referenced by a report or baseline");
                        }
                    Path targetDir = dir.resolve("pub-" + publicationId);
                    Path trash = dir.resolve("staging-delete-" + UUID.randomUUID());
                    Files.move(targetDir, trash, StandardCopyOption.ATOMIC_MOVE);
                    removeStage(trash);
                    return null;
                });
    }

    private static byte[] boundedFile(Path path, int max) throws IOException {
        if (Files.isSymbolicLink(path) || !Files.isRegularFile(path) || Files.size(path) > max)
            throw denied("Invalid or oversized evidence file");
        try (var in = Files.newInputStream(path)) {
            byte[] bytes = in.readNBytes(max + 1);
            if (bytes.length > max) throw denied("Evidence file exceeds bound");
            return bytes;
        }
    }

    private static void writeDurable(Path path, byte[] bytes) throws IOException {
        try (var ch =
                FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            var buffer = java.nio.ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) ch.write(buffer);
            ch.force(true);
        }
    }

    private static void removeStage(Path stage) throws IOException {
        try (var entries = Files.list(stage)) {
            for (var p : entries.toList()) Files.delete(p);
        }
        Files.delete(stage);
    }

    private static String id(String value) {
        if (value == null
                || !value.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))
            throw new IllegalArgumentException("Invalid opaque evidence ID");
        return value;
    }

    private static AutomationException missing() {
        return new AutomationException(
                AutomationFailure.Code.REFERENCE_NOT_FOUND, "Evidence not found in this project");
    }

    private static AutomationException denied(String message) {
        return new AutomationException(AutomationFailure.Code.OUTSIDE_PROJECT_SCOPE, message);
    }

    private static AutomationException storage(String message, Throwable cause) {
        return new AutomationException(AutomationFailure.Code.INFRASTRUCTURE_FAILURE, message);
    }
}
