package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ArenaBehaviourProvider;
import p.studio.api.project.EditorScene;
import p.studio.api.project.EditorScene.Transform;
import p.studio.api.project.GameObjectDocument.PositionChange;
import p.studio.api.project.PrefabSceneCoordinator;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.project.ProjectLocalStudioState;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.project.ProjectTarget;
import p.studio.api.project.SceneStorage;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ProjectDocuments.SceneConflict;
import p.studio.core.execution.DefaultExecutionSession;
import p.studio.core.project.ProjectLocalStudioStateStore;
import p.studio.core.project.ProjectPrefabFiles;
import p.studio.core.project.ProjectSceneFiles;
import p.studio.core.project.ProjectSourceFileReader;
import p.studio.core.support.ControlledOperations;
import p.studio.document.api.DocumentKey;
import p.studio.document.api.DocumentOrigin;
import p.studio.document.api.DocumentPublisher;
import p.studio.document.api.Publication;
import p.studio.document.api.PublicationJournal;
import p.studio.document.api.SaveResult;
import p.studio.document.impl.DefaultDocumentSession;
import p.studio.document.impl.FileDraftStore;
import p.vfs.api.VfsEntry;
import p.vfs.api.VfsEvent;
import p.vfs.impl.LocalVfs;

final class ProjectDocumentHandoffTest {
    @TempDir Path temporary;

    @Test
    void discardUnsavedSceneRestoresDiskAndClearsHistory() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("discard-project"));
        ProjectSceneFiles.create(root, "Beacon");
        try (var owned =
                ProjectDocumentSessionFactory.open(
                        root,
                        temporary.toRealPath().resolve("discard-private"),
                        "pbs",
                        Map.of(),
                        null)) {
            var registry = owned.scenes();
            var scene = registry.open("Beacon");
            scene.history().execute(() -> scene.add(null, "object", "Object"));
            assertTrue(registry.hasUnsavedScenes());
            assertEquals(1, scene.load().size());
            registry.discardChanges().get(10, TimeUnit.SECONDS);
            assertFalse(registry.hasUnsavedScenes());
            assertTrue(scene.load().isEmpty());
            assertFalse(scene.history().canUndo());
            registry.prepareClose().get(10, TimeUnit.SECONDS);
        }
    }

    @Test
    void sceneCloseWaitsForPendingCanvasOperations() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        ProjectSceneFiles.create(root, "Beacon");
        try (var owned =
                ProjectDocumentSessionFactory.open(
                        root, temporary.toRealPath().resolve("private"), "pbs", Map.of(), null)) {
            var adapter = owned.adapter(() -> null, null);
            var pending = new CompletableFuture<Void>();
            adapter.setSceneOperationBarrier(() -> pending);
            var close = adapter.prepareSceneClose().toCompletableFuture();
            assertFalse(close.isDone());
            pending.complete(null);
            close.get(10, TimeUnit.SECONDS);
        }
    }

    @Test
    void sceneCloseConflictSupportsExplicitResolutionAndRejectsStaleRevision() throws Exception {
        for (var choice : ProjectDocuments.SceneConflictChoice.values()) {
            var root = Files.createDirectory(temporary.toRealPath().resolve(choice.name()));
            ProjectSceneFiles.create(root, "Beacon");
            try (var owned =
                    ProjectDocumentSessionFactory.open(
                            root,
                            temporary.toRealPath().resolve("private-" + choice),
                            "pbs",
                            Map.of(),
                            null)) {
                var registry = owned.scenes();
                registry.open("Beacon");
                var document =
                        owned.documents()
                                .open(new DocumentKey("project", Path.of("scenes/Beacon.json")));
                var local = "{\"gameObjects\":[],\"local\":true}";
                var external = "{\"gameObjects\":[],\"external\":true}";
                assertTrue(document.replace(document.snapshot().revision(), local));
                Files.writeString(root.resolve("scenes/Beacon.json"), external);
                owned.documents().reconcileAll().join();
                assertThrows(CompletionException.class, () -> registry.prepareClose().join());
                var conflict = registry.conflicts().join().getFirst();
                assertEquals(local, conflict.localText());
                assertEquals(external, conflict.externalText());
                var stale =
                        new SceneConflict(
                                conflict.name(),
                                conflict.revision() - 1,
                                conflict.localText(),
                                conflict.externalText());
                assertThrows(
                        CompletionException.class, () -> registry.resolve(stale, choice).join());
                registry.resolve(conflict, choice).join();
                if (choice == ProjectDocuments.SceneConflictChoice.KEEP_LOCAL)
                    registry.publishOpenScenes().join();
                registry.prepareClose().join();
                assertEquals(
                        choice == ProjectDocuments.SceneConflictChoice.KEEP_LOCAL
                                ? local
                                : external,
                        Files.readString(root.resolve("scenes/Beacon.json")));
            }
        }
    }

    @Test
    void failedPrefabPublicationKeepsLocalReferenceAndPrefabSource() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        var original = ProjectSceneFiles.create(root, "Beacon");
        original.add(null, "root", "Root");
        var disk = Files.readString(root.resolve("scenes/Beacon.json"));
        var local = new AtomicReference<>(disk);
        var storage =
                new SceneStorage() {
                    @Override
                    public String read() {
                        return local.get();
                    }

                    @Override
                    public void replace(String expected, String replacement) throws IOException {
                        if (!local.compareAndSet(expected, replacement))
                            throw new IOException("stale");
                    }

                    @Override
                    public void flush() throws IOException {
                        throw new IOException("publication failed");
                    }
                };
        var scene = ProjectSceneFiles.withStorage(original, storage);
        scene.createPrefab("root", "Rig");
        var prefab = scene.load().getFirst().prefab().asset();
        assertTrue(Files.exists(root.resolve("prefabs").resolve(prefab.id() + ".json")));
        assertEquals(disk, Files.readString(root.resolve("scenes/Beacon.json")));
    }

    @Test
    void sceneSessionExtractsPrefabAndPublishesItsReference() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        var original = ProjectSceneFiles.create(root, "Beacon");
        original.add(null, "root", "Root");
        original.add("root", "child", "Child");
        try (var owned =
                ProjectDocumentSessionFactory.open(
                        root, temporary.toRealPath().resolve("private"), "pbs", Map.of(), null)) {
            var scene = owned.scenes().open("Beacon");
            var instance = scene.createPrefab("root", "Rig").getFirst();
            assertNotNull(instance.prefab());
            assertTrue(
                    Files.exists(
                            root.resolve("prefabs")
                                    .resolve(instance.prefab().asset().id() + ".json")));
            assertNull(ProjectSceneFiles.list(root).getFirst().load().getFirst().prefab());
            owned.scenes().publishOpenScenes().join();
            assertEquals(
                    instance.prefab().asset().id(),
                    ProjectSceneFiles.list(root)
                            .getFirst()
                            .load()
                            .getFirst()
                            .prefab()
                            .asset()
                            .id());
        }
    }

    @RepeatedTest(20)
    void sceneDeletionUsesVfsAndAllowsRecreation() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        try (var owned =
                ProjectDocumentSessionFactory.open(
                        root, temporary.toRealPath().resolve("private"), "pbs", Map.of(), null)) {
            var events = new CopyOnWriteArrayList<VfsEvent>();
            var observation = owned.filesystem().observe(events::add);
            var scene = owned.scenes().create("Scratch");
            scene.history().execute(() -> scene.add(null, "object", "Object"));
            assertFalse(scene.deleteIfEmpty());
            scene.history().execute(() -> scene.remove("object"));
            try {
                assertTrue(scene.deleteIfEmpty());
            } catch (RuntimeException failure) {
                throw new AssertionError("VFS events: " + events, failure);
            } finally {
                observation.subscription().close();
            }
            assertFalse(Files.exists(root.resolve("scenes/Scratch.json")));
            assertTrue(owned.scenes().list().isEmpty());
            var recreated = owned.scenes().create("Scratch");
            assertNotSame(scene, recreated);
            recreated.add(null, "new", "New");
            owned.scenes().publishOpenScenes().get(10, TimeUnit.SECONDS);
            assertEquals("new", recreated.load().getFirst().id());
        }
    }

    @Test
    void sceneDeletionPreservesExternalEdit() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        ProjectSceneFiles.create(root, "Scratch");
        try (var owned =
                ProjectDocumentSessionFactory.open(
                        root, temporary.toRealPath().resolve("private"), "pbs", Map.of(), null)) {
            var scene = owned.scenes().open("Scratch");
            var file = root.resolve("scenes/Scratch.json");
            var external = "{\"gameObjects\":[{\"id\":\"external\",\"name\":\"External\"}]}";
            Files.writeString(file, external);
            try {
                assertFalse(scene.deleteIfEmpty());
            } catch (UncheckedIOException expected) {
                // A stale local snapshot must be rejected before the VFS deletion.
            }
            assertEquals(external, Files.readString(file));
        }
    }

    @Test
    void projectSessionSuppliesSameSceneDocumentToItsConsumers() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        ProjectSceneFiles.create(root, "Beacon");
        try (var owned =
                ProjectDocumentSessionFactory.open(
                        root, temporary.toRealPath().resolve("private"), "pbs", Map.of(), null)) {
            var automation = new DefaultAutomationSession(root, new ControlledOperations());
            var adapter = owned.adapter(automation::enterManual, null);
            var reference = new ProjectReference("Beacon", "1", "pbs", 1, ProjectTarget.Game, root);
            var session =
                    new DefaultProjectSession(
                            reference,
                            new ProjectLocalStudioStateStore(new ObjectMapper()),
                            ProjectLocalStudioSetup.defaults(),
                            new DefaultExecutionSession(),
                            ProjectLocalStudioState.defaults(),
                            automation,
                            () -> {},
                            Optional.empty(),
                            Optional.empty(),
                            Optional.empty(),
                            Optional.of(adapter),
                            Optional.empty());
            var first = session.listScenes().getFirst();
            var second = session.listScenes().getFirst();
            assertSame(first, second);
            assertSame(first.history(), second.history());
            first.history().execute(() -> first.add(null, "object", "Object"));
            assertEquals("object", second.load().getFirst().id());
            var created = session.createScene("Created");
            assertSame(created, session.listScenes().getLast());
            owned.scenes().publishOpenScenes().get(10, TimeUnit.SECONDS);
        }
    }

    @Test
    void prefabOperationStopsWhenScenePublicationConflicts() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        ProjectSceneFiles.create(root, "Beacon");
        var work = new ArrayList<Runnable>();
        try (var owned =
                ProjectDocumentSessionFactory.open(
                        root, temporary.toRealPath().resolve("private"), "pbs", Map.of(), null)) {
            var registry =
                    new SceneDocumentRegistry(
                            root, null, owned.documents(), owned.filesystem(), work::add);
            var scene = registry.open("Beacon");
            scene.history().execute(() -> scene.add(null, "local", "Local"));
            var path = root.resolve("scenes/Beacon.json");
            var external = "{\"gameObjects\":[],\"external\":true}";
            Files.writeString(path, external);
            var called = new AtomicBoolean();
            assertThrows(
                    IllegalStateException.class,
                    () ->
                            registry.coordinatePrefab(() -> {
                                called.set(true);
                                return null;
                            }));
            assertFalse(called.get());
            assertEquals(external, Files.readString(path));
            assertEquals("local", scene.load().getFirst().id());
            registry.close();
            assertThrows(CompletionException.class, owned::close);
            owned.documents().reconcileAll().join();
            owned.documents()
                    .open(new DocumentKey("project", Path.of("scenes/Beacon.json")))
                    .discard();
        }
    }

    @Test
    void prefabCleanupPublishesAndReconcilesOpenScene() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        var original = ProjectSceneFiles.create(root, "Beacon");
        original.add(null, "root", "Root");
        original.add("root", "child", "Child");
        var instance = original.createPrefab("root", "Rig").getFirst();
        var asset = instance.prefab().asset();
        var child = instance.children().getFirst();
        original.movePositions(List.of(new PositionChange(child, new Transform(12, 8), false)));
        try (var owned =
                ProjectDocumentSessionFactory.open(
                        root, temporary.toRealPath().resolve("private"), "pbs", Map.of(), null)) {
            var scene = owned.scenes().open("Beacon");
            scene.history().execute(() -> scene.add(null, "other", "Other"));
            owned.scenes().publishOpenScenes().join();
            var coordinator =
                    new PrefabSceneCoordinator() {
                        @Override
                        public <T> T execute(Supplier<T> action) {
                            return owned.scenes().coordinatePrefab(action);
                        }
                    };
            var library =
                    new ProjectPrefabFiles(
                            root, ArenaBehaviourProvider.forLanguage("pbs"), coordinator);
            var source = library.open(asset);
            var history = source.history();
            history.execute(() -> source.remove(child.prefab().sourceId()));
            assertEquals(2, scene.load().size());
            assertTrue(scene.load().getFirst().children().isEmpty());
            assertFalse(
                    Files.readString(root.resolve("scenes/Beacon.json"))
                            .contains("positionOverrides"));
            history.undo();
            assertEquals(1, scene.load().getFirst().children().size());
            assertEquals(
                    new Transform(12, 8),
                    scene.load().getFirst().children().getFirst().transform());
        }
    }

    @Test
    void sceneRegistryListsAndCreatesSharedDocuments() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        ProjectSceneFiles.create(root, "Existing");
        try (var owned =
                ProjectDocumentSessionFactory.open(
                        root, temporary.toRealPath().resolve("private"), "pbs", Map.of(), null)) {
            var registry = owned.scenes();
            var existing = registry.list().getFirst();
            var created = registry.create("New");
            assertSame(existing, registry.open("Existing"));
            assertSame(created, registry.open("New"));
            assertEquals(
                    List.of("Existing", "New"),
                    registry.list().stream().map(EditorScene::name).toList());
            created.history().execute(() -> created.add(null, "object", "Object"));
            assertEquals(1, registry.list().getLast().load().size());
            registry.publishOpenScenes().get(10, TimeUnit.SECONDS);
        }
    }

    @Test
    void projectSessionOwnsSharedSceneRegistryAndPublishesOnBarrier() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        ProjectSceneFiles.create(root, "Beacon");
        var unopened = ProjectSceneFiles.create(root, "Unopened");
        unopened.add(null, "other", "Other");
        try (var owned =
                ProjectDocumentSessionFactory.open(
                        root, temporary.toRealPath().resolve("private"), "pbs", Map.of(), null)) {
            var first = owned.scenes().open("Beacon");
            var second = owned.scenes().open("Beacon");
            assertSame(first, second);
            assertSame(first.history(), second.history());
            first.history().execute(() -> first.add(null, "one", "One"));
            owned.scenes().publishOpenScenes().get(10, TimeUnit.SECONDS);
            var captured = owned.scenes().capturePublished();
            assertEquals(2, captured.scenes().size());
            assertEquals(
                    1,
                    new ObjectMapper()
                            .readTree(
                                    captured.scenes()
                                            .get(Path.of("scenes/Unopened.json"))
                                            .contents())
                            .path("gameObjects")
                            .size());
            var text = captured.scenes().get(Path.of("scenes/Beacon.json")).contents();
            assertEquals(1, new ObjectMapper().readTree(text).path("gameObjects").size());
            assertEquals(text, Files.readString(root.resolve("scenes/Beacon.json")));
            var frozen =
                    ProjectSceneFiles.capturedWithSchemas(
                            root,
                            Map.of(),
                            captured.scenes().entrySet().stream()
                                    .collect(
                                            Collectors.toUnmodifiableMap(
                                                    Map.Entry::getKey,
                                                    entry -> entry.getValue().contents())));
            first.history().execute(() -> first.add(null, "later", "Later"));
            assertEquals(1, frozen.getFirst().load().size());
            assertThrows(
                    UnsupportedOperationException.class,
                    () -> frozen.getFirst().add(null, "bad", "Bad"));
            owned.scenes().publishOpenScenes().join();
        }
    }

    @Test
    void sceneRegistrySharesDocumentHistoryAndWaitsForPublication() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        ProjectSceneFiles.create(root, "Beacon");
        var work = new ArrayList<Runnable>();
        try (var owned =
                ProjectDocumentSessionFactory.open(
                        root, temporary.toRealPath().resolve("private"), "pbs", Map.of(), null)) {
            var registry =
                    new SceneDocumentRegistry(
                            root, null, owned.documents(), owned.filesystem(), work::add);
            var first = registry.open("Beacon");
            assertSame(first, registry.open("Beacon"));
            var history = first.history();
            history.execute(() -> first.add(null, "object", "Object"));
            assertTrue(work.isEmpty());
            assertTrue(ProjectSceneFiles.list(root).getFirst().load().isEmpty());
            assertTrue(registry.hasUnsavedScenes());
            var unsavedClose = registry.prepareClose();
            work.removeFirst().run();
            assertThrows(CompletionException.class, unsavedClose::join);
            assertEquals(
                    1,
                    new ObjectMapper()
                            .readTree(
                                    registry.captureCurrent()
                                            .scenes()
                                            .get(Path.of("scenes/Beacon.json"))
                                            .contents())
                            .path("gameObjects")
                            .size());
            assertThrows(IOException.class, registry::capturePublished);
            var published = registry.publishOpenScenes();
            assertFalse(published.isDone());
            work.removeFirst().run();
            published.join();
            assertFalse(registry.hasUnsavedScenes());
            var savedClose = registry.prepareClose();
            work.removeFirst().run();
            savedClose.join();
            assertEquals(1, ProjectSceneFiles.list(root).getFirst().load().size());
            var captured = registry.capturePublished();
            var frozen = captured.scenes().get(Path.of("scenes/Beacon.json")).contents();
            history.execute(() -> first.add(null, "later", "Later"));
            assertThrows(IOException.class, registry::capturePublished);
            assertEquals(1, new ObjectMapper().readTree(frozen).path("gameObjects").size());
            var saveLater = registry.publishOpenScenes();
            work.removeFirst().run();
            saveLater.join();
            registry.close();
            assertThrows(IllegalStateException.class, () -> registry.open("Beacon"));
        }
    }

    @Test
    void editorSceneKeepsConsecutiveEditsWhileFirstVfsPublicationIsInFlight() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        var original = ProjectSceneFiles.create(root, "Beacon");
        var file = root.resolve("scenes/Beacon.json");
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var vfs = LocalVfs.open(root);
                var executor = Executors.newSingleThreadExecutor()) {
            var actual = new ProjectSceneDocumentPublisher(vfs, root);
            DocumentPublisher publisher =
                    new DocumentPublisher() {
                        @Override
                        public byte[] prepare(
                                DocumentKey key, VfsEntry expected, byte[] base, byte[] bytes)
                                throws IOException {
                            return actual.prepare(key, expected, base, bytes);
                        }

                        @Override
                        public Publication publish(
                                DocumentKey key,
                                VfsEntry expected,
                                byte[] base,
                                byte[] bytes,
                                byte[] receipt,
                                PublicationJournal journal)
                                throws IOException {
                            started.countDown();
                            try {
                                if (!release.await(10, TimeUnit.SECONDS))
                                    throw new IOException("timeout");
                            } catch (InterruptedException error) {
                                Thread.currentThread().interrupt();
                                throw new IOException(error);
                            }
                            return actual.publish(key, expected, base, bytes, receipt, journal);
                        }

                        @Override
                        public Publication reconcile(DocumentKey key, byte[] receipt)
                                throws IOException {
                            return actual.reconcile(key, receipt);
                        }
                    };
            try (var docs =
                    new DefaultDocumentSession(
                            Map.of(
                                    "project",
                                    new DocumentOrigin(vfs, false, publisher, path -> {})),
                            new FileDraftStore(temporary.toRealPath().resolve("recovery")))) {
                var doc = docs.open(new DocumentKey("project", Path.of("scenes/Beacon.json")));
                var session = new SceneDocumentSession(doc, executor);
                var first = ProjectSceneFiles.withStorage(original, session);
                var second = ProjectSceneFiles.withStorage(original, session);
                var history = first.history();
                assertSame(history, second.history());
                history.execute(() -> first.add(null, "one", "One"));
                session.whenPublished();
                assertTrue(started.await(10, TimeUnit.SECONDS));
                history.execute(() -> second.add(null, "two", "Two"));
                assertEquals(2, first.load().size());
                assertEquals(2, second.load().size());
                assertTrue(ProjectSceneFiles.list(root).getFirst().load().isEmpty());
                history.undo();
                assertEquals(1, first.load().size());
                var published = session.whenPublished();
                release.countDown();
                published.get(10, TimeUnit.SECONDS);
                assertEquals(1, ProjectSceneFiles.list(root).getFirst().load().size());
                assertEquals(doc.snapshot().text(), Files.readString(file));
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void editorSceneReadsAndEditsSharedVfsDocumentBeforePublication() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        var original = ProjectSceneFiles.create(root, "Beacon");
        var file = root.resolve("scenes/Beacon.json");
        var disk = Files.readString(file);
        var work = new ArrayList<Runnable>();
        try (var owned =
                ProjectDocumentSessionFactory.open(
                        root, temporary.toRealPath().resolve("private"), "pbs", Map.of(), null)) {
            var document =
                    owned.documents()
                            .open(new DocumentKey("project", Path.of("scenes/Beacon.json")));
            var session = new SceneDocumentSession(document, work::add);
            var scene = ProjectSceneFiles.withStorage(original, session);
            assertThrows(IllegalArgumentException.class, () -> scene.createPrefab("one", "Prefab"));
            assertThrows(UnsupportedOperationException.class, scene::deleteIfEmpty);
            var history = scene.history();
            history.execute(() -> scene.add(null, "one", "One"));
            history.execute(() -> scene.add(null, "two", "Two"));
            assertEquals(2, scene.load().size());
            assertEquals(disk, Files.readString(file));
            history.undo();
            assertEquals(1, scene.load().size());
            assertTrue(work.isEmpty());
            var complete = session.whenPublished();
            work.removeFirst().run();
            complete.join();
            assertEquals(1, ProjectSceneFiles.list(root).getFirst().load().size());
            history.redo();
            assertEquals(2, scene.load().size());
            var redoSave = session.whenPublished();
            work.removeFirst().run();
            redoSave.join();
            assertEquals(2, ProjectSceneFiles.list(root).getFirst().load().size());
        }
    }

    @Test
    void editorSceneRejectsStaleSessionWriteWithoutChangingSceneFile() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        var original = ProjectSceneFiles.create(root, "Beacon");
        var file = root.resolve("scenes/Beacon.json");
        var contents = Files.readString(file);
        var storage =
                new SceneStorage() {
                    @Override
                    public String read() {
                        return contents;
                    }

                    @Override
                    public void replace(String expected, String replacement) throws IOException {
                        throw new IOException("Scene revision changed");
                    }
                };
        var scene = ProjectSceneFiles.withStorage(original, storage);
        assertThrows(UncheckedIOException.class, () -> scene.add(null, "one", "One"));
        assertEquals(contents, Files.readString(file));
    }

    @Test
    void sceneSessionKeepsConsecutiveEditsAndUndoBeforePublishing() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        Files.createDirectory(root.resolve("scenes"));
        var scene = root.resolve("scenes/Beacon.json");
        var original = "{\"gameObjects\":[],\"unknown\":{\"keep\":true}}";
        Files.writeString(scene, original);
        var work = new ArrayList<Runnable>();
        try (var owned =
                ProjectDocumentSessionFactory.open(
                        root, temporary.toRealPath().resolve("private"), "pbs", Map.of(), null)) {
            var document =
                    owned.documents()
                            .open(new DocumentKey("project", Path.of("scenes/Beacon.json")));
            var session = new SceneDocumentSession(document, work::add);
            assertTrue(
                    session.edit(node -> {
                        node.withArray("gameObjects").addObject().put("id", "first");
                        return node;
                    }));
            assertTrue(
                    session.edit(node -> {
                        node.withArray("gameObjects").addObject().put("id", "second");
                        return node;
                    }));
            assertTrue(session.undo());
            assertEquals(original, Files.readString(scene));
            assertTrue(work.isEmpty());
            var local = new ObjectMapper().readTree(session.snapshot().text());
            assertEquals(1, local.path("gameObjects").size());
            assertTrue(local.path("unknown").path("keep").asBoolean());
            var published = session.whenPublished();
            assertFalse(published.isDone());
            work.removeFirst().run();
            published.join();
            assertEquals(session.snapshot().text(), Files.readString(scene));
            assertFalse(session.snapshot().dirty());
            assertTrue(session.redo());
            var redoSave = session.whenPublished();
            work.removeFirst().run();
            redoSave.join();
            assertEquals(
                    2,
                    new ObjectMapper()
                            .readTree(Files.readString(scene))
                            .path("gameObjects")
                            .size());
        }
    }

    @Test
    void sceneSessionRetainsLaterEditsWhenExternalChangeConflicts() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        Files.createDirectory(root.resolve("scenes"));
        var scene = root.resolve("scenes/Beacon.json");
        Files.writeString(scene, "{\"gameObjects\":[]}");
        var work = new ArrayList<Runnable>();
        try (var owned =
                ProjectDocumentSessionFactory.open(
                        root, temporary.toRealPath().resolve("private"), "pbs", Map.of(), null)) {
            var document =
                    owned.documents()
                            .open(new DocumentKey("project", Path.of("scenes/Beacon.json")));
            var session = new SceneDocumentSession(document, work::add);
            session.edit(node -> {
                node.withArray("gameObjects").addObject().put("id", "first");
                return node;
            });
            session.edit(node -> {
                node.withArray("gameObjects").addObject().put("id", "second");
                return node;
            });
            var external = "{\"gameObjects\":[],\"external\":true}";
            Files.writeString(scene, external);
            var pending = session.whenPublished();
            work.removeFirst().run();
            assertThrows(CompletionException.class, pending::join);
            assertEquals(external, Files.readString(scene));
            var local = new ObjectMapper().readTree(session.snapshot().text());
            assertEquals(2, local.path("gameObjects").size());
            assertTrue(session.snapshot().dirty());
            assertThrows(CompletionException.class, owned::close);
            owned.documents().reconcileAll().join();
            document.discard();
        }
    }

    @Test
    void projectDocumentSessionUsesOneAuthorityAndScenePublisherForManagedScene() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        Files.createDirectory(root.resolve("scenes"));
        var scene = root.resolve("scenes/Beacon.json");
        Files.writeString(scene, "{\"gameObjects\":[]}");
        var storage = temporary.toRealPath().resolve("private");
        var key = new DocumentKey("project", Path.of("scenes/Beacon.json"));
        try (var owned = ProjectDocumentSessionFactory.open(root, storage, "pbs", Map.of(), null)) {
            var document = owned.documents().open(key);
            assertSame(document, owned.documents().open(key));
            var changed =
                    "{\"gameObjects\":[],\"padding\":\"" + "x".repeat(4 * 1024 * 1024) + "\"}";
            assertTrue(document.replace(document.snapshot().revision(), changed));
            assertEquals(SaveResult.SAVED, document.save(document.snapshot().revision(), true));
            assertEquals(changed, Files.readString(scene));
        }
    }

    @Test
    void scenePublisherPublishesManagedSceneThroughVfsAndKeepsLaterExternalChanges()
            throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        Files.createDirectory(root.resolve("scenes"));
        var scene = root.resolve("scenes/Beacon.json");
        var original = "{\"gameObjects\":[],\"authoredTilemaps\":[]}";
        Files.writeString(scene, original);
        try (var vfs = LocalVfs.open(root);
                var session =
                        new DefaultDocumentSession(
                                Map.of(
                                        "project",
                                        new DocumentOrigin(
                                                vfs,
                                                false,
                                                new ProjectSceneDocumentPublisher(vfs, root),
                                                path -> {},
                                                ignored -> 8L * 1024 * 1024)),
                                new FileDraftStore(temporary.toRealPath().resolve("recovery")))) {
            var document = session.open(new DocumentKey("project", Path.of("scenes/Beacon.json")));
            var first = "{\"gameObjects\":[],\"authoredTilemaps\":[1]}";
            assertTrue(document.replace(document.snapshot().revision(), first));
            assertEquals(SaveResult.SAVED, document.save(document.snapshot().revision(), true));
            assertEquals(first, Files.readString(scene));
            assertTrue(
                    document.replace(
                            document.snapshot().revision(),
                            "{\"gameObjects\":[],\"authoredTilemaps\":[1,2]}"));
            var external = "{\"gameObjects\":[],\"external\":true}";
            Files.writeString(scene, external);
            assertEquals(SaveResult.CONFLICT, document.save(document.snapshot().revision(), true));
            assertEquals(external, Files.readString(scene));
            assertTrue(document.snapshot().dirty());
        }
    }

    @Test
    void scenePublisherRejectsNonScenePaths() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        try (var vfs = LocalVfs.open(root)) {
            var publisher = new ProjectSceneDocumentPublisher(vfs, root);
            var key = new DocumentKey("project", Path.of("assets/bank.json"));
            assertThrows(
                    IOException.class,
                    () -> publisher.prepare(key, null, new byte[0], new byte[0]));
        }
    }

    @Test
    void scenePublisherSupportsStructuredDocumentLargerThanSourceLimit() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        Files.createDirectory(root.resolve("scenes"));
        var scene = root.resolve("scenes/Large.json");
        Files.writeString(scene, "{\"gameObjects\":[]}");
        var large = "{\"gameObjects\":[],\"padding\":\"" + "x".repeat(4 * 1024 * 1024) + "\"}";
        try (var vfs = LocalVfs.open(root);
                var session =
                        new DefaultDocumentSession(
                                Map.of(
                                        "project",
                                        new DocumentOrigin(
                                                vfs,
                                                false,
                                                new ProjectSceneDocumentPublisher(vfs, root),
                                                path -> {},
                                                ignored -> 8L * 1024 * 1024)),
                                new FileDraftStore(temporary.toRealPath().resolve("recovery")))) {
            var document = session.open(new DocumentKey("project", Path.of("scenes/Large.json")));
            assertTrue(document.replace(document.snapshot().revision(), large));
            assertEquals(SaveResult.SAVED, document.save(document.snapshot().revision(), true));
            assertEquals(large, Files.readString(scene));
        }
    }

    @Test
    void sourcePublisherRejectsManagedSceneWithoutReplacingItsContents() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        Files.createDirectory(root.resolve("scenes"));
        var scene = root.resolve("scenes/Beacon.json");
        var original = "{\"gameObjects\":[],\"authoredTilemaps\":[]}";
        Files.writeString(scene, original);
        var files = new ProjectSourceFileReader(root);
        try (var vfs = LocalVfs.open(root);
                var session =
                        new DefaultDocumentSession(
                                Map.of(
                                        "project",
                                        new DocumentOrigin(
                                                vfs,
                                                false,
                                                new ProjectDocumentPublisher(vfs, files, "pbs"),
                                                path -> {})),
                                new FileDraftStore(temporary.toRealPath().resolve("recovery")))) {
            var document = session.open(new DocumentKey("project", Path.of("scenes/Beacon.json")));
            assertTrue(document.replace(document.snapshot().revision(), "{\"gameObjects\":[]}"));
            assertThrows(
                    IOException.class, () -> document.save(document.snapshot().revision(), true));
            assertTrue(document.snapshot().dirty());
            assertEquals(original, Files.readString(scene));
        }
    }

    @Test
    void conversionNeedsExplicitApprovalBeforeHandoff() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        Files.writeString(root.resolve("main.pbs"), "first\r\n");
        var files = new ProjectSourceFileReader(root);
        try (var vfs = LocalVfs.open(root);
                var session =
                        new DefaultDocumentSession(
                                Map.of(
                                        "project",
                                        new DocumentOrigin(
                                                vfs,
                                                false,
                                                new ProjectDocumentPublisher(vfs, files, "pbs"),
                                                path -> {})),
                                new FileDraftStore(temporary.toRealPath().resolve("recovery")))) {
            var adapter = new ProjectDocumentAdapter(session, () -> () -> {}, null);
            var source = (ProjectSourceReader.Snapshot) files.read("main.pbs", "pbs", () -> false);
            var document = session.open(new DocumentKey("project", Path.of("main.pbs")));
            var binding = adapter.open(new ProjectDocumentAdmission(adapter, source, document));
            binding.replace(0, 0, 5, "second");
            var confirmation = new AtomicReference<CompletableFuture<Boolean>>();
            adapter.setHandoffConversionConfirmation(paths -> {
                assertEquals(List.of("main.pbs"), paths);
                var result = new CompletableFuture<Boolean>();
                confirmation.set(result);
                return result;
            });
            var handoff = adapter.handoff();
            var denied = handoff.saveAll().toCompletableFuture();
            assertFalse(denied.isDone());
            confirmation.get().complete(false);
            assertThrows(CompletionException.class, denied::join);
            assertEquals("first\r\n", Files.readString(root.resolve("main.pbs")));
            var approved = handoff.saveAll().toCompletableFuture();
            confirmation.get().complete(true);
            approved.join();
            assertEquals("second\n", Files.readString(root.resolve("main.pbs")));
        }
    }
}
