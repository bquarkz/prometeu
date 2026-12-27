package p.studio.core.session;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import p.studio.core.project.ProjectSourceFileReader;
import p.studio.document.api.DocumentOrigin;
import p.studio.document.impl.DefaultDocumentSession;
import p.studio.document.impl.TransactionalDraftStore;
import p.studio.document.impl.TransactionalRecoveryStore;
import p.vfs.impl.LocalVfs;
import p.vfs.impl.LocalVfsOptions;

/**
 * Transitional composition. Remove when session construction owns the document lifecycle; keep
 * disconnected until handoff, private recovery and SDK lifecycle are validated.
 */
final class ProjectDocumentSessionFactory {
    private ProjectDocumentSessionFactory() {}

    static ProjectDocumentOwned open(
            Path projectRoot,
            Path privateStorage,
            String language,
            Map<String, DocumentOrigin> additionalOrigins,
            InstalledDocumentOrigins installed)
            throws IOException {
        var root = projectRoot.toRealPath();
        var requestedStorage = privateStorage.toAbsolutePath().normalize();
        Files.createDirectories(
                requestedStorage,
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        var cursor = requestedStorage.getRoot();
        for (var part : requestedStorage) {
            cursor = cursor.resolve(part);
            if (Files.isSymbolicLink(cursor))
                throw new IOException("Draft storage contains a symbolic link");
        }
        var storage = requestedStorage.toRealPath();
        if (storage.startsWith(root))
            throw new IOException("Draft storage must be outside the project");
        var filesystem = openDocumentVfs(root);
        try {
            var reader = new ProjectSourceFileReader(root);
            var publisher = new ProjectDocumentPublisher(filesystem, reader, language);
            var origins = new HashMap<>(additionalOrigins);
            if (installed != null
                    && origins.putIfAbsent(
                                    "installed",
                                    new DocumentOrigin(
                                            installed.installedDocumentVfs(),
                                            true,
                                            null,
                                            installed::releaseInstalledDocument))
                            != null)
                throw new IllegalArgumentException("Installed origin is reserved");
            if (origins.putIfAbsent(
                            "project", new DocumentOrigin(filesystem, false, publisher, path -> {}))
                    != null) throw new IllegalArgumentException("Project origin is reserved");
            var recovery = new TransactionalRecoveryStore(storage.resolve(projectIdentity(root)));
            var drafts = new TransactionalDraftStore(recovery);
            return new ProjectDocumentOwned(
                    new DefaultDocumentSession(origins, drafts),
                    filesystem,
                    recovery,
                    reader,
                    language);
        } catch (IOException | RuntimeException failure) {
            filesystem.close();
            throw failure;
        }
    }

    static LocalVfs openDocumentVfs(Path root) throws IOException {
        return LocalVfs.open(
                root,
                LocalVfsOptions.defaults()
                        .excluding(path -> ".studio".equalsIgnoreCase(path.getName(0).toString())));
    }

    private static String projectIdentity(Path root) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(root.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
