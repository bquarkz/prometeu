package p.studio.core.session;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import p.studio.api.project.ArenaBehaviourProvider;
import p.studio.api.project.EditorScene;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ProjectDocuments.SceneConflict;
import p.studio.api.session.ProjectDocuments.SceneConflictChoice;
import p.studio.core.project.ProjectSceneFiles;
import p.studio.document.api.ConflictResolution;
import p.studio.document.api.DocumentKey;
import p.studio.document.impl.DefaultDocumentSession;
import p.vfs.api.Vfs;
import p.vfs.api.VfsStatus;

/** Shares one Scene authority per project document and exposes a publication barrier. */
final class SceneDocumentRegistry {
    private record OpenScene(EditorScene scene, SceneDocumentSession session) {}

    record CapturedScene(String contents, long revision) {}

    record SceneCapture(Map<Path, CapturedScene> scenes) {
        SceneCapture {
            scenes = Map.copyOf(scenes);
        }
    }

    private final Path project;
    private final ArenaBehaviourProvider behaviours;
    private final DefaultDocumentSession documents;
    private final Vfs filesystem;
    private final Executor worker;
    private final Map<Path, OpenScene> open = new HashMap<>();
    private boolean closed;

    private CompletableFuture<Void> reconcileScenes() {
        return documents.reconcileMatching(
                key -> key.origin().equals("project") && key.path().startsWith("scenes"));
    }

    SceneDocumentRegistry(
            Path project,
            ArenaBehaviourProvider behaviours,
            DefaultDocumentSession documents,
            Vfs filesystem,
            Executor worker) {
        this.project = Objects.requireNonNull(project).toAbsolutePath().normalize();
        this.behaviours = behaviours;
        this.documents = Objects.requireNonNull(documents);
        this.filesystem = Objects.requireNonNull(filesystem);
        this.worker = Objects.requireNonNull(worker);
    }

    /** Performs I/O when opening a Scene and must run on a worker. */
    synchronized EditorScene open(String name) throws IOException {
        if (closed) throw new IllegalStateException("Scene registry is closed");
        if (name == null
                || name.isBlank()
                || name.contains("/")
                || name.contains("\\")
                || name.equals(".")
                || name.equals("..")) throw new IllegalArgumentException("Invalid Scene name");
        Path path = Path.of("scenes").resolve(name + ".json");
        var existing = open.get(path);
        if (existing != null) return existing.scene();
        var scenes =
                behaviours == null
                        ? ProjectSceneFiles.list(project)
                        : ProjectSceneFiles.list(project, behaviours);
        var source =
                scenes.stream()
                        .filter(scene -> scene.name().equals(name))
                        .findFirst()
                        .orElseThrow(() -> new IOException("Scene is unavailable: " + name));
        var document = documents.open(new DocumentKey("project", path));
        var session =
                new SceneDocumentSession(
                        document,
                        worker,
                        expected -> delete(path, expected),
                        () -> reconcileScenes().join());
        var scene = ProjectSceneFiles.withStorage(source, session);
        open.put(path, new OpenScene(scene, session));
        return scene;
    }

    private void delete(Path path, String expected) throws IOException {
        final OpenScene entry;
        synchronized (this) {
            if (closed || (entry = open.get(path)) == null)
                throw new IOException("Scene session is unavailable: " + path);
        }
        try {
            reconcileScenes().join();
        } catch (CompletionException failure) {
            throw new IOException(
                    "Scene could not be published before deletion: " + path, failure.getCause());
        }
        var document = entry.session().snapshot();
        if (document.dirty()
                || document.conflict()
                || document.uncertain()
                || document.unavailable()
                || document.closed()
                || document.recoveryError() != null
                || !document.text().equals(expected))
            throw new IOException("Scene changed or is not published: " + path);
        var observed = filesystem.refresh();
        var file = observed.entries().get(path);
        if (observed.degraded() || file == null)
            throw new IOException("Scene is unavailable: " + path);
        var text =
                StandardCharsets.UTF_8
                        .newDecoder()
                        .decode(ByteBuffer.wrap(filesystem.read(path)))
                        .toString();
        if (text.startsWith("\ufeff")) text = text.substring(1);
        if (!text.replace("\r\n", "\n").replace('\r', '\n').equals(expected))
            throw new IOException("Scene changed before deletion: " + path);
        var result = filesystem.delete(path, file.revision());
        if (result.status() != VfsStatus.APPLIED)
            throw new IOException("Scene deletion failed: " + result.status());
        entry.session().close();
        synchronized (this) {
            open.remove(path, entry);
        }
    }

    synchronized List<EditorScene> list() throws IOException {
        var result = new ArrayList<EditorScene>();
        for (String name : sceneNames()) result.add(open(name));
        return List.copyOf(result);
    }

    /** Serializes direct prefab transactions with Scene edits and reconciles their results. */
    <T> T coordinatePrefab(Supplier<T> operation) {
        synchronized (ProjectSceneFiles.class) {
            try {
                capturePublished();
            } catch (IOException | CompletionException failure) {
                throw new IllegalStateException(
                        "Cannot edit prefab while Scenes are unpublished", failure);
            }
            RuntimeException error = null;
            try {
                return operation.get();
            } catch (RuntimeException failure) {
                error = failure;
                throw failure;
            } finally {
                try {
                    capturePublished();
                } catch (IOException failure) {
                    if (error != null) error.addSuppressed(failure);
                    else
                        throw new IllegalStateException(
                                "Cannot reconcile Scenes after prefab edit", failure);
                }
            }
        }
    }

    synchronized EditorScene create(String name) throws IOException {
        if (closed) throw new IllegalStateException("Scene registry is closed");
        var scene =
                behaviours == null
                        ? ProjectSceneFiles.create(project, name)
                        : ProjectSceneFiles.create(project, name, behaviours);
        filesystem.refresh();
        return open(scene.name());
    }

    /** Waits for current open Scenes to become clean; failures remain visible to the caller. */
    synchronized CompletableFuture<Void> publishOpenScenes() {
        if (closed)
            return CompletableFuture.failedFuture(
                    new IllegalStateException("Scene registry is closed"));
        var pending = new ArrayList<CompletableFuture<Void>>();
        for (var entry : open.values()) pending.add(entry.session().whenPublished());
        return CompletableFuture.allOf(pending.toArray(CompletableFuture[]::new));
    }

    synchronized boolean hasUnsavedScenes() {
        return open.values().stream().anyMatch(entry -> entry.session().snapshot().dirty());
    }

    CompletableFuture<Void> discardChanges() {
        return CompletableFuture.runAsync(
                () -> {
                    reconcileScenes().join();
                    synchronized (this) {
                        for (var entry : open.values()) {
                            if (!entry.session().snapshot().dirty()) continue;
                            try {
                                entry.session().discard();
                            } catch (IOException failure) {
                                throw new CompletionException(failure);
                            }
                        }
                    }
                },
                worker);
    }

    CompletableFuture<Void> prepareClose() {
        return CompletableFuture.runAsync(
                () -> {
                    try {
                        capturePublished();
                    } catch (IOException failure) {
                        throw new CompletionException(failure);
                    }
                },
                worker);
    }

    CompletableFuture<List<SceneConflict>> conflicts() {
        return CompletableFuture.supplyAsync(
                () -> {
                    try {
                        reconcileScenes().join();
                    } catch (CompletionException failure) {
                        throw failure;
                    }
                    synchronized (this) {
                        return open.values().stream()
                                .map(entry -> {
                                    var state = entry.session().snapshot();
                                    return state.conflict()
                                                    && !state.uncertain()
                                                    && !state.unavailable()
                                                    && !state.closed()
                                            ? new SceneConflict(
                                                    entry.scene().name(),
                                                    state.revision(),
                                                    state.text(),
                                                    state.externalText())
                                            : null;
                                })
                                .filter(Objects::nonNull)
                                .sorted(Comparator.comparing(SceneConflict::name))
                                .toList();
                    }
                },
                worker);
    }

    CompletableFuture<Void> resolve(SceneConflict conflict, SceneConflictChoice choice) {
        return CompletableFuture.runAsync(
                () -> {
                    final OpenScene entry;
                    synchronized (this) {
                        entry = open.get(Path.of("scenes").resolve(conflict.name() + ".json"));
                    }
                    if (entry == null) throw new IllegalStateException("Scene is unavailable");
                    try {
                        entry.session()
                                .resolve(
                                        conflict.revision(),
                                        choice == ProjectDocuments.SceneConflictChoice.KEEP_LOCAL
                                                ? ConflictResolution.KEEP_LOCAL
                                                : ConflictResolution.LOAD_EXTERNAL);
                    } catch (IOException failure) {
                        throw new CompletionException(failure);
                    }
                },
                worker);
    }

    /** Captures all project Scenes only if their published revisions are stable. */
    synchronized SceneCapture capturePublished() throws IOException {
        return capture(false);
    }

    /** Captures the current in-memory revisions without publishing them. */
    synchronized SceneCapture captureCurrent() throws IOException {
        return capture(true);
    }

    private SceneCapture capture(boolean allowDirty) throws IOException {
        if (closed) throw new IOException("Scene registry is closed");
        var names = sceneNames();
        for (String name : names) open(name);
        try {
            reconcileScenes().join();
        } catch (CompletionException failure) {
            throw new IOException(
                    "Scene sources could not be reconciled before capture", failure.getCause());
        }
        var result = new HashMap<Path, CapturedScene>();
        for (var entry : open.entrySet()) {
            var snapshot = entry.getValue().session().snapshot();
            if ((!allowDirty && snapshot.dirty())
                    || snapshot.conflict()
                    || snapshot.uncertain()
                    || snapshot.unavailable()
                    || snapshot.closed()
                    || snapshot.recoveryError() != null)
                throw new IOException("Scene is not published: " + entry.getKey());
            result.put(entry.getKey(), new CapturedScene(snapshot.text(), snapshot.revision()));
        }
        for (var entry : open.entrySet()) {
            var snapshot = entry.getValue().session().snapshot();
            var captured = result.get(entry.getKey());
            if (snapshot.revision() != captured.revision()
                    || (!allowDirty && snapshot.dirty())
                    || snapshot.conflict()
                    || snapshot.uncertain()
                    || snapshot.unavailable()
                    || snapshot.closed()
                    || snapshot.recoveryError() != null)
                throw new IOException("Scene changed while capturing: " + entry.getKey());
        }
        if (!names.equals(sceneNames()))
            throw new IOException("Scene list changed while capturing");
        return new SceneCapture(result);
    }

    private List<String> sceneNames() throws IOException {
        try {
            return (behaviours == null
                            ? ProjectSceneFiles.list(project)
                            : ProjectSceneFiles.list(project, behaviours))
                    .stream().map(EditorScene::name).toList();
        } catch (UncheckedIOException failure) {
            throw failure.getCause();
        }
    }

    synchronized void close() {
        closed = true;
        open.clear();
    }

    synchronized boolean isClosed() {
        return closed;
    }
}
