package p.studio.app.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.channels.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;
import p.studio.api.automation.AutomationConnectionLifecycle;

/**
 * The lock inode outlives a publication. Its OS lock, not a stale PID/file, establishes ownership.
 */
public final class ProjectConnectionPublisher implements AutomationConnectionLifecycle {
    private final LocalMcpServer server;
    private final ObjectMapper mapper;

    public ProjectConnectionPublisher(LocalMcpServer server, ObjectMapper mapper) {
        this.server = server;
        this.mapper = mapper;
    }

    @Override
    public Publication prepare(Path projectRoot) throws Exception {
        Path root = projectRoot.toRealPath();
        final String instance = server.instanceId();
        final var endpoint = server.connection().endpoint();
        if (ProjectConnectionFiles.tracked(root, ProjectConnectionFiles.RELATIVE))
            throw new IllegalStateException("Connection file is tracked");
        ProjectConnectionFiles.ignore(root, ".studio/mcp/");
        Path directory = ProjectConnectionFiles.directory(root),
                lockPath = directory.resolve("publication.lock");
        if (Files.exists(lockPath, LinkOption.NOFOLLOW_LINKS))
            ProjectConnectionFiles.requirePrivate(lockPath, false);
        var channel =
                FileChannel.open(
                        lockPath,
                        Set.of(
                                StandardOpenOption.CREATE,
                                StandardOpenOption.WRITE,
                                LinkOption.NOFOLLOW_LINKS),
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rw-------")));
        FileLock lock;
        try {
            lock = channel.tryLock();
            if (lock == null) throw new AutomationConnectionLifecycle.OwnershipConflict();
        } catch (OverlappingFileLockException conflict) {
            channel.close();
            throw new AutomationConnectionLifecycle.OwnershipConflict();
        } catch (Exception conflict) {
            channel.close();
            throw conflict;
        }
        var credential = server.credentials().prepare(root);
        return new Publication() {
            private boolean published, closed;

            public void publish() throws Exception {
                var value =
                        mapper.createObjectNode()
                                .put("schemaVersion", 1)
                                .put("instanceId", instance)
                                .put("projectRoot", root.toString())
                                .put("endpoint", endpoint.toString())
                                .put("credential", credential.secret())
                                .put("catalogFingerprint", server.catalogFingerprint());
                ProjectConnectionFiles.atomicPrivateWrite(
                        directory.resolve("connection.json"), mapper.writeValueAsBytes(value));
                published = true;
            }

            public void activate() {
                server.activateCredential(instance, credential);
            }

            public void invalidate() {
                credential.invalidate();
            }

            public synchronized void close() throws Exception {
                if (closed) return;
                closed = true;
                invalidate();
                try {
                    if (published
                            && Files.exists(
                                    directory.resolve("connection.json"),
                                    LinkOption.NOFOLLOW_LINKS)) {
                        var current = ProjectConnectionFiles.read(root, mapper);
                        if (instance.equals(current.instanceId())
                                && credential.secret().equals(current.credential()))
                            Files.delete(directory.resolve("connection.json"));
                    }
                } finally {
                    try {
                        lock.release();
                    } finally {
                        channel.close();
                    }
                }
            }
        };
    }
}
