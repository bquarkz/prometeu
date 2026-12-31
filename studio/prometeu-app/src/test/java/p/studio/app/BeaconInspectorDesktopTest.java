package p.studio.app;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javafx.application.Platform;
import javafx.scene.control.TabPane;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeView;
import javafx.stage.Stage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import p.studio.api.operation.OperationExecutor;
import p.studio.api.preferences.RuntimeSettingsStore;
import p.studio.api.preferences.WindowStateStore;
import p.studio.api.project.KnownProjects;
import p.studio.api.project.ProjectCatalog;
import p.studio.api.project.ProjectLanguageCatalog;
import p.studio.api.session.ProjectSessionFactory;
import p.studio.api.shipper.Shipper;
import p.studio.app.runtime.studio.StudioRuntimeGateway;
import p.studio.core.execution.DefaultExecutionControllerFactory;
import p.studio.core.project.ProjectAccessRegistry;
import p.studio.core.project.ProjectLocalStudioSetupStore;
import p.studio.ui.javafx.appearance.PresentationSettings;
import p.studio.ui.javafx.preferences.SettingsStore;
import p.studio.ui.javafx.window.StudioWindowCoordinator;
import p.studio.ui.javafx.window.WindowResources;

/** Exercises real project observation and both inspectors in a desktop Studio session. */
class BeaconInspectorDesktopTest {
    @TempDir Path temp;

    @Test
    void externalBehaviourChangesRefreshBothInspectorsWithoutRewritingPrefab() throws Exception {
        var source = Path.of("../test-projects/beacon-workshop").toRealPath();
        var project = temp.resolve("Beacon");
        try (var paths = Files.walk(source)) {
            for (var path : paths.toList()) {
                var target = project.resolve(source.relativize(path));
                if (Files.isDirectory(path)) Files.createDirectories(target);
                else Files.copy(path, target);
            }
        }
        var actors = project.resolve("src/game/actors.pbs");
        var original = Files.readString(actors);
        var field = "[BehaviourRef(target=\"SpriteRenderer\")] renderer: int;";
        int behaviour = original.indexOf("rom BeaconActorDef");
        assertTrue(behaviour >= 0, "BeaconActorDef was not found");
        int offset = original.indexOf(field, behaviour);
        int end = original.indexOf('}', behaviour);
        assertTrue(offset >= 0 && end > offset, "BeaconActor.renderer was not found");
        var withExtra =
                original.substring(0, offset + field.length())
                        + "\n    [BehaviourRef(target=\"SpriteRenderer\")] renderer2: int;"
                        + original.substring(offset + field.length());
        var changedType =
                original.substring(0, offset)
                        + "renderer: int;"
                        + original.substring(offset + field.length());
        writeExternal(actors, withExtra);
        var prefab = project.resolve("prefabs/c2c2e891-47d7-4926-b46f-7ae5d467d1d1.json");
        var json = new ObjectMapper();
        var data = json.readTree(prefab.toFile());
        ((ObjectNode) data.at("/gameObjects/0/behaviourProperties/BeaconActor"))
                .put("renderer2", "terminal");
        json.writeValue(prefab.toFile(), data);
        var serialized = Files.readString(prefab);

        var oldHome = System.getProperty("user.home");
        var home = Files.createDirectory(temp.resolve("home"));
        System.setProperty("user.home", home.toString());
        var ready = new CountDownLatch(1);
        Platform.startup(ready::countDown);
        assertTrue(ready.await(15, TimeUnit.SECONDS));
        Platform.setImplicitExit(false);
        try (var spring =
                new SpringApplicationBuilder(StudioApplicationConfiguration.class)
                        .web(WebApplicationType.NONE)
                        .headless(false)
                        .run()) {
            var session =
                    fx(() -> {
                        var stage = new Stage();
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
                        var runtime = spring.getBean(RuntimeSettingsStore.class);
                        var execution =
                                new DefaultExecutionControllerFactory(
                                        spring.getBean(Shipper.class),
                                        new StudioRuntimeGateway(
                                                spring.getBean(ObjectMapper.class)),
                                        spring.getBean(OperationExecutor.class),
                                        spring.getBean(ProjectAccessRegistry.class));
                        var window =
                                new StudioWindowCoordinator(
                                        stage,
                                        spring.getBean(ProjectCatalog.class),
                                        spring.getBean(KnownProjects.class),
                                        spring.getBean(ProjectSessionFactory.class),
                                        execution,
                                        spring.getBean(ProjectLocalStudioSetupStore.class)::save,
                                        spring.getBean(ExecutorService.class),
                                        resources,
                                        spring.getBean(ProjectLanguageCatalog.class),
                                        spring.getBean(WindowStateStore.class),
                                        runtime,
                                        runtime.load());
                        window.showLauncher();
                        window.openProject(project);
                        return new Desktop(stage, window);
                    });
            try {
                await(
                        "project shell",
                        () ->
                                fx(() ->
                                        session.window().projectSession() != null
                                                && session.stage()
                                                                .getScene()
                                                                .lookup("#project-tabs")
                                                        != null));
                assertEquals(
                        project.toRealPath(),
                        fx(() ->
                                session.window()
                                        .projectSession()
                                        .projectReference()
                                        .rootPath()
                                        .toRealPath()));
                selectTab(session.stage(), "prefabs-tab");
                awaitNode(session.stage(), "#reference-BeaconActor-renderer2", true);
                writeExternal(actors, original);
                awaitNode(session.stage(), "#reference-BeaconActor-renderer2", false);
                awaitNode(session.stage(), "#reference-BeaconActor-renderer", true);
                assertEquals(serialized, Files.readString(prefab));

                selectTab(session.stage(), "arenas-tab");
                await(
                        "Beacon Workshop hierarchy",
                        () ->
                                fx(() -> {
                                    var tree =
                                            (TreeView<String>)
                                                    session.stage()
                                                            .getScene()
                                                            .lookup("#arena-hierarchy");
                                    if (tree == null) return false;
                                    var arena = find(tree.getRoot(), "Beacon Workshop");
                                    if (arena == null) return false;
                                    arena.setExpanded(true);
                                    return true;
                                }));
                await(
                        "Beacon 1 inspector",
                        () ->
                                fx(() -> {
                                    var tree =
                                            (TreeView<String>)
                                                    session.stage()
                                                            .getScene()
                                                            .lookup("#arena-hierarchy");
                                    var object = find(tree.getRoot(), "Beacon 1");
                                    if (object == null) return false;
                                    tree.getSelectionModel().select(object);
                                    return session.stage()
                                                    .getScene()
                                                    .lookup("#reference-BeaconActor-renderer")
                                            != null;
                                }));
                writeExternal(actors, withExtra);
                awaitNode(session.stage(), "#reference-BeaconActor-renderer2", true);
                writeExternal(actors, original);
                awaitNode(session.stage(), "#reference-BeaconActor-renderer2", false);
                awaitNode(session.stage(), "#reference-BeaconActor-renderer", true);
                writeExternal(actors, changedType);
                awaitNode(session.stage(), "#repair-BeaconActor-renderer-source", true);

                selectTab(session.stage(), "prefabs-tab");
                awaitNode(session.stage(), "#repair-BeaconActor-renderer-source", true);
                writeExternal(actors, original);
                awaitNode(session.stage(), "#reference-BeaconActor-renderer", true);
                writeExternal(actors, changedType);
                awaitNode(session.stage(), "#repair-BeaconActor-renderer-source", true);
                assertEquals(serialized, Files.readString(prefab));
            } finally {
                var closed = fx(() -> session.window().closeAsync());
                closed.toCompletableFuture().get(30, TimeUnit.SECONDS);
                fx(() -> {
                    session.stage().close();
                    return null;
                });
            }
        } finally {
            Platform.exit();
            System.setProperty("user.home", oldHome);
        }
    }

    private record Desktop(Stage stage, StudioWindowCoordinator window) {}

    private static void writeExternal(Path path, String content) throws Exception {
        var process =
                new ProcessBuilder(
                                "python3",
                                "-c",
                                "import pathlib,sys; pathlib.Path(sys.argv[1]).write_bytes(sys.stdin.buffer.read())",
                                path.toString())
                        .start();
        try {
            try (var input = process.getOutputStream()) {
                input.write(content.getBytes(StandardCharsets.UTF_8));
            }
            assertTrue(process.waitFor(15, TimeUnit.SECONDS), "external edit timed out");
            assertEquals(0, process.exitValue(), "external edit failed");
        } finally {
            if (process.isAlive()) process.destroyForcibly().waitFor();
        }
    }

    private static void selectTab(Stage stage, String id) throws Exception {
        fx(() -> {
            var tabs = (TabPane) stage.getScene().lookup("#project-tabs");
            tabs.getSelectionModel()
                    .select(
                            tabs.getTabs().stream()
                                    .filter(tab -> id.equals(tab.getId()))
                                    .findFirst()
                                    .orElseThrow());
            return null;
        });
    }

    private static TreeItem<String> find(TreeItem<String> node, String text) {
        if (text.equals(node.getValue())) return node;
        for (var child : node.getChildren()) {
            var match = find(child, text);
            if (match != null) return match;
        }
        return null;
    }

    private static void awaitNode(Stage stage, String selector, boolean present) throws Exception {
        await(
                selector + (present ? " appears" : " disappears"),
                () -> fx(() -> (stage.getScene().lookup(selector) != null) == present));
    }

    private static void await(String description, Callable<Boolean> condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (System.nanoTime() < deadline) {
            if (condition.call()) return;
            Thread.sleep(100);
        }
        fail("Timed out waiting for " + description);
    }

    private static <T> T fx(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action);
        Platform.runLater(task);
        return task.get(20, TimeUnit.SECONDS);
    }
}
