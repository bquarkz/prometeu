package p.studio.ui.javafx.window;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javafx.animation.AnimationTimer;
import javafx.application.Platform;
import javafx.scene.control.Button;
import javafx.scene.control.DialogPane;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextArea;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.automation.AgentIntegrationPreparation;
import p.studio.api.automation.AutomationConnectionLifecycle;
import p.studio.api.execution.ExecutionControllerFactory;
import p.studio.api.operation.OperationExecutor;
import p.studio.api.project.KnownProjects;
import p.studio.api.project.ProjectCatalog;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.project.ProjectTarget;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ProjectSession;
import p.studio.api.session.ProjectSessionFactory;
import p.studio.core.project.ProjectAccessRegistry;
import p.studio.core.project.ProjectLocalStudioSetupStore;
import p.studio.core.project.ProjectLocalStudioStateStore;
import p.studio.core.project.ProjectSceneFiles;
import p.studio.core.session.DefaultProjectSessionFactory;
import p.studio.document.api.DocumentKey;
import p.studio.document.impl.DefaultDocumentSession;
import p.studio.ui.javafx.appearance.PresentationSettings;
import p.studio.ui.javafx.preferences.SettingsStore;

@Tag("integration")
class SceneConflictCloseDesktopTest {
    @TempDir Path temporary;

    @BeforeAll
    static void start() throws Exception {
        var ready = new CountDownLatch(1);
        Platform.startup(ready::countDown);
        assertTrue(ready.await(15, TimeUnit.SECONDS));
        Platform.setImplicitExit(false);
    }

    @AfterAll
    static void stop() {
        Platform.exit();
    }

    private static <T> T fx(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action);
        Platform.runLater(task);
        return task.get(15, TimeUnit.SECONDS);
    }

    @SuppressWarnings("unchecked")
    private static <T> T stub(Class<T> type) {
        return (T)
                Proxy.newProxyInstance(
                        type.getClassLoader(),
                        new Class<?>[] {type},
                        (proxy, method, args) -> {
                            var result = method.getReturnType();
                            if (result == Optional.class) return Optional.empty();
                            if (result == List.class) return List.of();
                            if (result == boolean.class) return false;
                            if (result == Path.class) return Path.of("/tmp");
                            return null;
                        });
    }

    @Test
    void unsavedScenesDialogOffersDiscardAndRunsIt() throws Exception {
        var discarded = new AtomicBoolean();
        var waiting = new CompletableFuture<Void>();
        var documents =
                (ProjectDocuments)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {ProjectDocuments.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "discardSceneChanges" -> {
                                                discarded.set(true);
                                                yield CompletableFuture.completedFuture(null);
                                            }
                                            case "hasUnsavedScenes" ->
                                                    CompletableFuture.completedFuture(false);
                                            case "prepareSceneClose" -> waiting;
                                            default ->
                                                    throw new UnsupportedOperationException(
                                                            method.getName());
                                        });
        var project =
                (ProjectSession)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {ProjectSession.class},
                                (proxy, method, args) -> {
                                    if (method.getName().equals("documents"))
                                        return Optional.of(documents);
                                    throw new UnsupportedOperationException(method.getName());
                                });
        var coordinator =
                fx(() -> {
                    var settings = PresentationSettings.defaults(Locale.ENGLISH);
                    var resources =
                            new WindowResources(
                                    settings,
                                    new SettingsStore() {
                                        public PresentationSettings load() {
                                            return settings;
                                        }

                                        public void save(PresentationSettings value) {}
                                    });
                    var stage = new Stage();
                    var result =
                            new StudioWindowCoordinator(
                                    stage,
                                    stub(ProjectCatalog.class),
                                    stub(KnownProjects.class),
                                    stub(ProjectSessionFactory.class),
                                    stub(ExecutionControllerFactory.class),
                                    (a, b) -> {},
                                    Runnable::run,
                                    resources);
                    var field = StudioWindowCoordinator.class.getDeclaredField("project");
                    field.setAccessible(true);
                    field.set(result, project);
                    stage.show();
                    var method =
                            StudioWindowCoordinator.class.getDeclaredMethod(
                                    "confirmSaveScenesForClose", ProjectDocuments.class);
                    method.setAccessible(true);
                    method.invoke(result, documents);
                    return result;
                });
        try {
            fx(() -> {
                var pane =
                        Window.getWindows().stream()
                                .filter(w -> w.getScene() != null)
                                .map(w -> w.getScene().lookup("#scene-close-unsaved-dialog"))
                                .filter(DialogPane.class::isInstance)
                                .map(DialogPane.class::cast)
                                .findFirst()
                                .orElseThrow();
                assertNotNull(pane.lookup("#scene-close-unsaved-save"));
                assertNotNull(pane.lookup("#scene-close-unsaved-cancel"));
                ((Button) pane.lookup("#scene-close-unsaved-discard")).fire();
                return null;
            });
            assertTrue(discarded.get());
        } finally {
            fx(() -> {
                var field = StudioWindowCoordinator.class.getDeclaredField("lifecycle");
                field.setAccessible(true);
                ((AnimationTimer) field.get(coordinator)).stop();
                List.copyOf(Window.getWindows()).forEach(Window::hide);
                return null;
            });
        }
    }

    @Test
    void closingShowsBothVersionsAndAppliesExplicitChoice() throws Exception {
        var root = Files.createDirectory(temporary.resolve("project"));
        ProjectSceneFiles.create(root, "Beacon");
        var mapper = new ObjectMapper();
        var factory =
                new DefaultProjectSessionFactory(
                        new ProjectLocalStudioStateStore(mapper),
                        new ProjectLocalStudioSetupStore(mapper),
                        new ProjectAccessRegistry(),
                        stub(OperationExecutor.class),
                        AutomationConnectionLifecycle.none(),
                        AgentIntegrationPreparation.unavailable(),
                        ignored -> Optional.empty(),
                        ignored -> Optional.empty(),
                        ignored -> Optional.of((ProjectSourceReader) (request, cancelled) -> null));
        factory.setDocumentStorage(temporary.resolve("private"));
        var reference = new ProjectReference("Beacon", "1", "pbs", 1, ProjectTarget.Game, root);
        var actualProject = factory.open(reference);
        actualProject.listScenes();
        var actualDocuments = actualProject.documents().orElseThrow();
        var authorityField = actualDocuments.getClass().getDeclaredField("documents");
        authorityField.setAccessible(true);
        var authority = (DefaultDocumentSession) authorityField.get(actualDocuments);
        var text = authority.open(new DocumentKey("project", Path.of("scenes/Beacon.json")));
        var local = "{\"gameObjects\":[],\"local\":true}";
        var external = "{\"gameObjects\":[],\"disk\":true}";
        assertTrue(text.replace(text.snapshot().revision(), local));
        Files.writeString(root.resolve("scenes/Beacon.json"), external);
        authority.reconcileAll().join();
        var reviewed = actualDocuments.sceneConflicts().toCompletableFuture().join().getFirst();
        var decision = new AtomicReference<ProjectDocuments.SceneConflictChoice>();
        var prepares = new AtomicInteger();
        var wait = new CompletableFuture<Void>();
        var documents =
                (ProjectDocuments)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {ProjectDocuments.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "hasUnsavedScenes" ->
                                                    CompletableFuture.completedFuture(false);
                                            case "prepareSceneClose" ->
                                                    prepares.getAndIncrement() == 0
                                                            ? actualDocuments.prepareSceneClose()
                                                            : wait;
                                            case "sceneConflicts" ->
                                                    actualDocuments.sceneConflicts();
                                            case "resolveSceneConflict" -> {
                                                assertEquals(reviewed, args[0]);
                                                decision.set(
                                                        (ProjectDocuments.SceneConflictChoice)
                                                                args[1]);
                                                yield actualDocuments.resolveSceneConflict(
                                                        (ProjectDocuments.SceneConflict) args[0],
                                                        (ProjectDocuments.SceneConflictChoice)
                                                                args[1]);
                                            }
                                            default ->
                                                    throw new UnsupportedOperationException(
                                                            method.getName());
                                        });
        var project =
                (ProjectSession)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {ProjectSession.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "documents" -> Optional.of(documents);
                                            case "projectReference" -> reference;
                                            default ->
                                                    throw new UnsupportedOperationException(
                                                            method.getName());
                                        });
        var coordinator =
                fx(() -> {
                    var settings = PresentationSettings.defaults(Locale.ENGLISH);
                    var resources =
                            new WindowResources(
                                    settings,
                                    new SettingsStore() {
                                        public PresentationSettings load() {
                                            return settings;
                                        }

                                        public void save(PresentationSettings value) {}
                                    });
                    var stage = new Stage();
                    var result =
                            new StudioWindowCoordinator(
                                    stage,
                                    stub(ProjectCatalog.class),
                                    stub(KnownProjects.class),
                                    stub(ProjectSessionFactory.class),
                                    stub(ExecutionControllerFactory.class),
                                    (a, b) -> {},
                                    Runnable::run,
                                    resources);
                    var field = StudioWindowCoordinator.class.getDeclaredField("project");
                    field.setAccessible(true);
                    field.set(result, project);
                    stage.show();
                    result.requestCloseProject();
                    return result;
                });
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (System.nanoTime() < deadline
                    && fx(() ->
                            Window.getWindows().stream()
                                    .noneMatch(w ->
                                            w.getScene() != null
                                                    && w.getScene()
                                                                    .lookup(
                                                                            "#scene-close-conflict-dialog")
                                                            != null))) Thread.sleep(25);
            fx(() -> {
                var pane =
                        Window.getWindows().stream()
                                .filter(w -> w.getScene() != null)
                                .map(w -> w.getScene().lookup("#scene-close-conflict-dialog"))
                                .filter(DialogPane.class::isInstance)
                                .map(DialogPane.class::cast)
                                .findFirst()
                                .orElseThrow();
                var tabs = (TabPane) pane.getContent();
                assertEquals(local, ((TextArea) tabs.getTabs().get(0).getContent()).getText());
                assertEquals(external, ((TextArea) tabs.getTabs().get(1).getContent()).getText());
                ((Button) pane.lookup("#scene-close-keep-local")).fire();
                return null;
            });
            while (System.nanoTime() < deadline && prepares.get() < 2) Thread.sleep(25);
            assertEquals(ProjectDocuments.SceneConflictChoice.KEEP_LOCAL, decision.get());
            assertEquals(2, prepares.get());
            actualDocuments.saveScenes().toCompletableFuture().get(10, TimeUnit.SECONDS);
            actualDocuments.prepareSceneClose().toCompletableFuture().get(10, TimeUnit.SECONDS);
            assertEquals(local, Files.readString(root.resolve("scenes/Beacon.json")));
        } finally {
            fx(() -> {
                var field = StudioWindowCoordinator.class.getDeclaredField("lifecycle");
                field.setAccessible(true);
                ((AnimationTimer) field.get(coordinator)).stop();
                List.copyOf(Window.getWindows()).forEach(Window::hide);
                return null;
            });
            factory.close();
        }
    }
}
