package p.studio.app;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import javafx.application.Platform;
import javafx.scene.control.*;
import javafx.scene.input.*;
import javafx.stage.Stage;
import javax.imageio.ImageIO;
import p.studio.api.execution.*;
import p.studio.api.preferences.*;
import p.studio.api.project.*;
import p.studio.api.session.*;
import p.studio.core.project.ProjectLocalStudioSetupStore;
import p.studio.ui.javafx.appearance.*;
import p.studio.ui.javafx.preferences.SettingsStore;
import p.studio.ui.javafx.window.*;

final class DebugDesktopSupport {
    static <T> T fx(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action);
        Platform.runLater(task);
        return task.get(15, TimeUnit.SECONDS);
    }

    static void await(Callable<Boolean> condition) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < end) {
            if (condition.call()) return;
            Thread.sleep(20);
        }
        fail("Desktop condition timed out");
    }

    static void start() throws Exception {
        var ready = new CompletableFuture<Void>();
        Platform.startup(() -> {
            Platform.setImplicitExit(false);
            ready.complete(null);
        });
        ready.get(15, TimeUnit.SECONDS);
    }

    static void end() {
        Platform.exit();
    }

    static void fire(Stage stage, String id) throws Exception {
        fx(() -> {
            var b = (ButtonBase) stage.getScene().lookup("#" + id);
            assertNotNull(b, id);
            assertFalse(b.isDisabled(), id);
            b.fire();
            return null;
        });
    }

    record Harness(StudioWindowCoordinator window, Stage stage, ExecutorService worker)
            implements AutoCloseable {
        @Override
        public void close() throws Exception {
            fx(window::closeAsync).toCompletableFuture().get(15, TimeUnit.SECONDS);
            worker.shutdown();
            assertTrue(worker.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    static Harness launch(
            ProjectCatalog catalog,
            KnownProjects known,
            ProjectLocalStudioSetupStore setups,
            WindowStateStore windows,
            RuntimeSettingsStore runtimes,
            ExecutionControllerFactory executions,
            ProjectSessionFactory sessions)
            throws Exception {
        return launch(
                catalog,
                known,
                setups,
                windows,
                runtimes,
                executions,
                sessions,
                Executors.newFixedThreadPool(3));
    }

    private static Harness launch(
            ProjectCatalog catalog,
            KnownProjects known,
            ProjectLocalStudioSetupStore setups,
            WindowStateStore windows,
            RuntimeSettingsStore runtimes,
            ExecutionControllerFactory executions,
            ProjectSessionFactory sessions,
            ExecutorService executor)
            throws Exception {
        var initial = PresentationSettings.defaults(Locale.ENGLISH);
        var resources =
                new WindowResources(
                        initial,
                        new SettingsStore() {
                            public PresentationSettings load() {
                                return initial;
                            }

                            public void save(PresentationSettings value) {
                                assertFalse(Platform.isFxApplicationThread());
                            }
                        });
        String global = runtimes.load();
        Stage stage = fx(Stage::new);
        var window =
                fx(() ->
                        new StudioWindowCoordinator(
                                stage,
                                catalog,
                                known,
                                sessions,
                                executions,
                                setups::save,
                                executor,
                                resources,
                                () -> List.of(),
                                windows,
                                runtimes,
                                global));
        fx(() -> {
            window.showLauncher();
            return null;
        });
        await(() -> fx(() -> window.launcherStage().isShowing()));
        return new Harness(window, stage, executor);
    }

    static void filterDocumentTree(TreeView<?> tree, String query) throws Exception {
        fx(() -> {
            var filter = (TextField) tree.getParent().lookup(".text-field");
            assertNotNull(filter);
            filter.setText(query);
            tree.scrollTo(0);
            return null;
        });
    }

    static TreeCell<?> selectDocumentLeaf(TreeView<?> tree, String name) throws Exception {
        filterDocumentTree(tree, name);
        return selectDocumentLeafInFilteredTree(tree, name);
    }

    private static TreeCell<?> selectDocumentLeafInFilteredTree(TreeView<?> tree, String name)
            throws Exception {
        await(() -> fx(() -> hasSourceRow(tree, name) || hasSourceRow(tree, "src/" + name)));
        return fx(() -> {
            var label = hasSourceRow(tree, name) ? name : "src/" + name;
            var cell = fileRow(tree, label);
            tree.getSelectionModel().select(cell.getIndex());
            tree.requestFocus();
            return cell;
        });
    }

    static void enterSource(TreeView<?> tree) {
        tree.requestFocus();
        tree.fireEvent(
                new KeyEvent(
                        KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false));
    }

    static TreeView<?> showFilesForOpening(Harness h) throws Exception {
        if (!fx(
                () ->
                        ((ToggleButton) h.stage.getScene().lookup("#code-show-sources"))
                                .isSelected())) {
            fire(h.stage, "code-show-sources");
        }
        return awaitDocumentTree(h, "code-sources-tree", "files");
    }

    static TreeView<?> awaitDocumentTree(Harness h, String treeId, String navigator)
            throws Exception {
        await(() ->
                fx(() -> {
                    var tree = expansionTree(h.stage, treeId);
                    return tree != null
                            && tree.getRoot() != null
                            && !tree.getRoot().getChildren().isEmpty()
                            && h.stage.getScene().lookup("#code-" + navigator + "-expand-all")
                                    != null;
                }));
        return fx(() -> expansionTree(h.stage, treeId));
    }

    static void openDocumentLeaf(TreeView<?> tree, String name) throws Exception {
        selectDocumentLeaf(tree, name);
        fx(() -> {
            enterSource(tree);
            return null;
        });
    }

    static void openCode(Harness harness, ProjectReference ref) throws Exception {
        open(harness, ref);
        fx(() -> {
            harness.stage.setWidth(1250);
            harness.stage.setHeight(960);
            final var tabs = (TabPane) harness.stage.getScene().lookup("#project-tabs");
            tabs.getSelectionModel().select(tabWithId(tabs, "code-tab"));
            return null;
        });
    }

    private static TreeView<?> expansionTree(Stage stage, String id) {
        return (TreeView<?>) stage.getScene().lookup("#" + id);
    }

    static boolean hasSourceRow(TreeView<?> tree, String name) {
        if (tree == null || tree.getScene() == null) {
            return false;
        }
        tree.getScene().getRoot().applyCss();
        tree.getScene().getRoot().layout();
        return tree.lookupAll(".tree-cell").stream()
                .filter(TreeCell.class::isInstance)
                .map(node -> ((TreeCell<?>) node).getText())
                .anyMatch(name::equals);
    }

    private static TreeCell<?> fileRow(TreeView<?> tree, String name) {
        tree.getScene().getRoot().applyCss();
        tree.getScene().getRoot().layout();
        return tree.lookupAll(".tree-cell").stream()
                .filter(TreeCell.class::isInstance)
                .map(node -> (TreeCell<?>) node)
                .filter(cell -> name.equals(cell.getText()))
                .findFirst()
                .orElseThrow(() ->
                        new AssertionError(
                                "Missing Files row "
                                        + name
                                        + " in "
                                        + tree.getWidth()
                                        + "×"
                                        + tree.getHeight()
                                        + " tree. Materialized rows: "
                                        + tree.lookupAll(".tree-cell").stream()
                                                .filter(TreeCell.class::isInstance)
                                                .map(node -> ((TreeCell<?>) node).getText())
                                                .toList()));
    }

    static void open(Harness harness, ProjectReference project) throws Exception {
        fx(() -> {
            harness.window.openProject(project.rootPath());
            return null;
        });
        await(() -> fx(() -> harness.window.projectSession() != null));
    }

    static Tab tabWithId(TabPane tabs, String id) {
        return tabs.getTabs().stream()
                .filter(tab -> id.equals(tab.getId()))
                .findFirst()
                .orElseThrow();
    }

    static void capture(Stage stage, String name) throws Exception {
        fx(() -> {
            var image = stage.getScene().snapshot(null);
            var output =
                    new BufferedImage(
                            (int) image.getWidth(),
                            (int) image.getHeight(),
                            BufferedImage.TYPE_INT_ARGB);
            for (int y = 0; y < output.getHeight(); y++)
                for (int x = 0; x < output.getWidth(); x++)
                    output.setRGB(x, y, image.getPixelReader().getArgb(x, y));
            var file = Path.of("build/studio-play-qualification", name);
            Files.createDirectories(file.getParent());
            ImageIO.write(output, "png", file.toFile());
            return null;
        });
    }
}
