package p.studio.app;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;
import static p.studio.app.StudioDesktopTreeSupport.*;
import static p.studio.app.StudioDesktopUiSupport.*;
import static p.studio.app.StudioDesktopWindowSupport.*;

import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.ComboBox;
import javafx.scene.control.MenuButton;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TabPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.TreeCell;
import javafx.scene.control.TreeView;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.shape.SVGPath;
import javafx.stage.Stage;
import p.studio.ui.javafx.i18n.StudioLanguage;

final class StudioProjectNavigatorSupport {
    static void fireStructure(Stage stage, String key) throws Exception {
        fx(() -> {
            var menu = (MenuButton) stage.getScene().lookup("#code-structure-menu");
            assertFalse(menu.isDisabled());
            var entry =
                    menu.getItems().stream()
                            .filter(item -> ("code-structure-" + key).equals(item.getId()))
                            .findFirst()
                            .orElseThrow();
            entry.fire();
            return null;
        });
    }

    static Set<Node> footerGlyphs(Scene scene) {
        return codeFooter(scene).getGraphic().lookupAll(".code-glyph");
    }

    static void refreshCodeFrom(Node node) {
        node.fireEvent(
                new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.F5, false, false, false, false));
    }

    static boolean sourceAnalysisError(TreeView<?> tree, String name, boolean expected) {
        var label = hasSourceRow(tree, name) ? name : "src/" + name;
        if (!hasSourceRow(tree, label)) {
            return false;
        }
        var row = fileRow(tree, label);
        return visibleStatuses(row).contains("error") == expected
                && row.getAccessibleText().contains("Errors in last analysis: 1") == expected;
    }

    static List<String> visibleStatuses(TreeCell<?> row) {
        return row.getGraphic().lookupAll(".code-tree-status").stream()
                .filter(Node::isVisible)
                .sorted(Comparator.comparingDouble(StudioDesktopTreeSupport::left))
                .map(node ->
                        node.getStyleClass().stream()
                                .filter(style ->
                                        style.startsWith("code-tree-")
                                                && !style.equals("code-tree-status"))
                                .map(style -> style.substring("code-tree-".length()))
                                .findFirst()
                                .orElseThrow())
                .toList();
    }

    static List<String> fileRowGlyphs(TreeView<?> tree, String name) {
        return visibleFileGlyphs(fileRow(tree, name)).map(SVGPath::getContent).toList();
    }

    static Stream<SVGPath> visibleFileGlyphs(TreeCell<?> row) {
        return row.getGraphic().lookupAll(".code-glyph").stream()
                .map(SVGPath.class::cast)
                .filter(glyph -> glyph.getParent().isVisible());
    }

    static void changeFilesLanguage(Harness h, StudioLanguage language) throws Exception {
        fx(() -> {
            h.window.openPreferences();
            return null;
        });
        Stage preferences = settings();
        fx(() -> {
            ((ComboBox<StudioLanguage>) preferences.getScene().lookup("#language-select"))
                    .setValue(language);
            return null;
        });
        fire(preferences, "settings-apply");
        await(() -> fx(() -> !preferences.isShowing()));
    }

    static void showCodeDividers(Stage stage) throws Exception {
        fx(() -> {
            stage.setWidth(1250);
            stage.setHeight(960);
            var scene = stage.getScene();
            var tabs = (TabPane) scene.lookup("#project-tabs");
            tabs.getSelectionModel().select(tabWithId(tabs, "code-tab"));
            for (String view :
                    List.of("right-top", "right-bottom", "analysis", "logs", "problems")) {
                ((ToggleButton) scene.lookup("#code-show-" + view)).fire();
            }
            return null;
        });
        await(() ->
                fx(() -> {
                    var root = stage.getScene().getRoot();
                    root.applyCss();
                    root.layout();
                    return ((SplitPane) root.lookup("#code-lower-dock")).getWidth() > 0;
                }));
    }
}
