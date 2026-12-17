package p.studio.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import javafx.application.Platform;
import javafx.geometry.Bounds;
import javafx.geometry.Orientation;
import javafx.geometry.Rectangle2D;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.SnapshotParameters;
import javafx.scene.canvas.Canvas;
import javafx.scene.layout.Region;
import javafx.scene.layout.HBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.Polygon;
import javafx.scene.control.*;
import javafx.scene.input.*;
import javafx.scene.shape.SVGPath;
import javafx.scene.text.Text;
import javafx.stage.Stage;
import javafx.stage.Screen;
import javafx.stage.Window;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.ai.*;
import p.studio.api.automation.*;
import p.studio.api.execution.*;
import p.studio.api.preferences.*;
import p.studio.api.project.ProjectLocalStudioSetup.EditorIndentationSetup;
import p.studio.api.project.*;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentsState;
import p.studio.api.project.ProjectLocalStudioState.CodeEditorState;
import p.studio.api.session.*;
import p.studio.app.compiler.CompilerProjectBundledSources;
import p.studio.app.compiler.CompilerProjectSolution;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.core.execution.DefaultExecutionSession;
import p.studio.core.project.*;
import p.studio.core.session.DefaultProjectSessionFactory;
import p.studio.core.session.LspLifecyclePort;
import p.studio.core.session.ProjectAgentConnection;
import p.studio.ui.javafx.appearance.*;
import p.studio.ui.javafx.i18n.StudioLanguage;
import p.studio.ui.javafx.preferences.SettingsStore;
import p.studio.ui.javafx.window.*;

import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

import static p.studio.app.StudioDesktopWindowSupport.*;

import static p.studio.app.StudioDesktopUiSupport.*;
import static p.studio.app.StudioDesktopTreeSupport.*;
import static p.studio.app.StudioDesktopEditorSupport.*;

class StudioDesktopTreeSupport {
    static void assertSourceRevealed(Harness h, TreeView<?> tree, String path, Node editor,
                                             int caret, int anchor, int tabCount, boolean editable) throws Exception {
        await(() -> fx(() -> {
            var selection = tree.getSelectionModel().getSelectedItem();
            return h.stage.getScene().getFocusOwner() == tree && selection != null
                    && tree.getSelectionModel().getSelectedIndex() >= 0 && codeFooter(h.stage.getScene()).getText().contains(path);
        }));
        fx(() -> {
            assertEquals("", ((TextField) tree.getParent().lookup(".text-field")).getText());
            assertSame(editor, activeDocumentEditor(h.stage));
            assertEquals(caret, editorCall(editor, "getCaretPosition"));
            assertEquals(anchor, editorCall(editor, "getAnchor"));
            assertEquals(editable, editorCall(editor, "isEditable"));
            assertEquals(tabCount, openDocumentTabs(h.stage).getTabs().size());
            return null;
        });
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

    static TreeCell<?> selectDocumentLeafInFilteredTree(TreeView<?> tree, String name) throws Exception {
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
        tree.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false));
    }

    static TreeView<?> showFilesForOpening(Harness h) throws Exception {
        if (!fx(() -> ((ToggleButton) h.stage.getScene().lookup("#code-show-sources")).isSelected())) {
            fire(h.stage, "code-show-sources");
        }
        return awaitDocumentTree(h, "code-sources-tree", "files");
    }

    static TreeView<?> awaitDocumentTree(Harness h, String treeId, String navigator) throws Exception {
        await(() -> fx(() -> {
            var tree = expansionTree(h.stage, treeId);
            return tree != null && tree.getRoot() != null && !tree.getRoot().getChildren().isEmpty()
                    && h.stage.getScene().lookup("#code-" + navigator + "-expand-all") != null;
        }));
        return fx(() -> expansionTree(h.stage, treeId));
    }

    static void openDocumentLeaf(TreeView<?> tree, String name) throws Exception {
        selectDocumentLeaf(tree, name);
        fx(() -> { enterSource(tree); return null; });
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

    static TreeView<?> expansionTree(Stage stage, String id) {
        return (TreeView<?>) stage.getScene().lookup("#" + id);
    }

    static boolean hasSourceRow(TreeView<?> tree, String name) {
        if (tree == null || tree.getScene() == null) {
            return false;
        }
        tree.getScene().getRoot().applyCss();
        tree.getScene().getRoot().layout();
        return tree.lookupAll(".tree-cell").stream().filter(TreeCell.class::isInstance)
                .map(node -> ((TreeCell<?>) node).getText()).anyMatch(name::equals);
    }

    static TreeCell<?> fileRow(TreeView<?> tree, String name) {
        tree.getScene().getRoot().applyCss();
        tree.getScene().getRoot().layout();
        return tree.lookupAll(".tree-cell").stream().filter(TreeCell.class::isInstance)
                .map(node -> (TreeCell<?>) node).filter(cell -> name.equals(cell.getText()))
                .findFirst().orElseThrow(() -> new AssertionError("Missing Files row " + name
                        + " in " + tree.getWidth() + "×" + tree.getHeight() + " tree. Materialized rows: "
                        + tree.lookupAll(".tree-cell").stream().filter(TreeCell.class::isInstance)
                                .map(node -> ((TreeCell<?>) node).getText()).toList()));
    }

    static double left(Node node) {
        return node.localToScene(node.getLayoutBounds()).getMinX();
    }

    @SuppressWarnings("unchecked")
    static void changeFilesAppearance(Harness h, Theme theme, double scale) throws Exception {
        fx(() -> { h.window.openPreferences(); return null; });
        Stage preferences = settings();
        fx(() -> {
            ((ComboBox<Theme>) preferences.getScene().lookup("#theme-select")).setValue(theme);
            ((ComboBox<Double>) preferences.getScene().lookup("#scale-select")).setValue(scale);
            return null;
        });
        fire(preferences, "settings-apply");
        await(() -> fx(() -> !preferences.isShowing()));
    }

    static void open(Harness harness,ProjectReference project)throws Exception {
        fx(()->{harness.window.openProject(project.rootPath());return null;});await(()->fx(()->harness.window.projectSession()!=null));
    }

    static void closeProject(Harness harness)throws Exception {
        fx(()->{harness.window.requestCloseProject();return null;});await(()->fx(()->harness.window.projectSession()==null&&harness.window.launcherStage().isShowing()));
    }
}
