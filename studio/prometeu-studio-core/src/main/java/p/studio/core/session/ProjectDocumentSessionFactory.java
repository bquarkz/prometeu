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
import java.util.concurrent.Executors;
import p.studio.api.project.ArenaBehaviourProvider;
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
            var publisher =
                    new ProjectRoutedDocumentPublisher(
                            new ProjectDocumentPublisher(filesystem, reader, language),
                            new ProjectSceneDocumentPublisher(filesystem, root));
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
                            "project",
                            new DocumentOrigin(
                                    filesystem,
                                    false,
                                    publisher,
                                    _ -> {},
                                    path ->
                                            ProjectSceneDocumentPublisher.handles(path)
                                                    ? 32L * 1024 * 1024
                                                    : DocumentOrigin.DEFAULT_TEXT_BYTE_LIMIT))
                    != null) throw new IllegalArgumentException("Project origin is reserved");
            var recovery = new TransactionalRecoveryStore(storage.resolve(projectIdentity(root)));
            var drafts = new TransactionalDraftStore(recovery);
            var documents = new DefaultDocumentSession(origins, drafts);
            var sceneWorker =
                    Executors.newSingleThreadExecutor(task -> {
                        var thread = new Thread(task, "scene-publication");
                        thread.setDaemon(true);
                        return thread;
                    });
            var scenes =
                    new SceneDocumentRegistry(
                            root,
                            ArenaBehaviourProvider.forLanguage(language),
                            documents,
                            filesystem,
                            sceneWorker);
            return new ProjectDocumentOwned(
                    documents, filesystem, recovery, reader, language, scenes, sceneWorker);
        } catch (IOException | RuntimeException failure) {
            filesystem.close();
            throw failure;
        }
    }

    static LocalVfs openDocumentVfs(Path root) throws IOException {
        return LocalVfs.open(
                root,
                LocalVfsOptions.defaults()
                        .excluding(path -> {
                            if (".studio".equalsIgnoreCase(path.getName(0).toString())) return true;
                            String name = path.getFileName().toString();
                            return name.endsWith(".tmp")
                                    && (name.startsWith(".scene-")
                                            || name.startsWith(".prefab-cleanup-")
                                            || name.startsWith(".vfs-"));
                        }));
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
