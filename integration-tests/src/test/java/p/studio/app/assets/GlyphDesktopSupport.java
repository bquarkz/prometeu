package p.studio.app.assets;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import javafx.application.Platform;
import javafx.css.PseudoClass;
import javafx.event.EventType;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.*;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.*;
import javafx.stage.Window;
import org.junit.jupiter.api.*;
import p.studio.api.assets.*;
import p.studio.ui.javafx.appearance.*;
import p.studio.ui.javafx.assets.*;
import p.studio.ui.javafx.i18n.*;

final class GlyphDesktopSupport {
    static <T> T fx(Callable<T> work) throws Exception {
        var task = new FutureTask<>(work);
        Platform.runLater(task);
        return task.get(15, TimeUnit.SECONDS);
    }

    interface Check {
        boolean ready() throws Exception;
    }

    static void await(Check check) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!check.ready()) {
            if (System.nanoTime() > deadline) fail("Bank view did not settle");
            Thread.sleep(20);
        }
    }

    static void drag(Canvas atlas, double x1, double y1, double x2, double y2) throws Exception {
        fx(() -> {
            atlas.getOnMousePressed()
                    .handle(
                            mouse(
                                    MouseEvent.MOUSE_PRESSED,
                                    x1,
                                    y1,
                                    MouseButton.PRIMARY,
                                    true,
                                    false));
            atlas.getOnMouseDragged()
                    .handle(
                            mouse(
                                    MouseEvent.MOUSE_DRAGGED,
                                    x2,
                                    y2,
                                    MouseButton.PRIMARY,
                                    true,
                                    false));
            atlas.getOnMouseReleased()
                    .handle(
                            mouse(
                                    MouseEvent.MOUSE_RELEASED,
                                    x2,
                                    y2,
                                    MouseButton.PRIMARY,
                                    false,
                                    false));
            return null;
        });
    }

    static MouseEvent mouse(
            EventType<MouseEvent> type,
            double x,
            double y,
            MouseButton button,
            boolean primary,
            boolean middle) {
        return new MouseEvent(
                type, x, y, x, y, button, 1, false, false, false, false, primary, middle, false,
                false, false, true, null);
    }

    static void assertAlternatingRows(ListView<?> list) {
        list.applyCss();
        list.layout();
        var rows =
                list.lookupAll(".list-cell").stream()
                        .filter(ListCell.class::isInstance)
                        .map(node -> (ListCell<?>) node)
                        .filter(row -> !row.isEmpty())
                        .sorted(Comparator.comparingInt(ListCell::getIndex))
                        .toList();
        var even = rows.stream().filter(row -> row.getIndex() % 2 == 0).findFirst().orElseThrow();
        var odd = rows.stream().filter(row -> row.getIndex() % 2 == 1).findFirst().orElseThrow();
        var hover = PseudoClass.getPseudoClass("hover");
        var selected = PseudoClass.getPseudoClass("selected");
        for (var row : List.of(even, odd)) {
            row.pseudoClassStateChanged(hover, false);
            row.pseudoClassStateChanged(selected, false);
        }
        try {
            list.applyCss();
            assertNotEquals(
                    even.getBackground().getFills().getFirst().getFill(),
                    odd.getBackground().getFills().getFirst().getFill());
        } finally {
            for (var row : List.of(even, odd)) {
                row.pseudoClassStateChanged(hover, row.isHover());
                row.pseudoClassStateChanged(selected, row.isSelected());
            }
        }
    }

    static TreeItem<?> findTreeItem(TreeItem<?> root, String name) {
        if (root.getValue() != null && name.equals(root.getValue().toString())) return root;
        for (var child : root.getChildren()) {
            var result = findTreeItem(child, name);
            if (result != null) return result;
        }
        return null;
    }

    static VBox paletteCard(TabPane tabs, String id) {
        var groups = (VBox) tabs.lookup("#palette-originals");
        for (var node : groups.getChildren())
            for (var card : ((VBox) node).getChildren())
                if (id.equals(card.getUserData())) return (VBox) card;
        throw new AssertionError("Missing palette card: " + id);
    }

    static void click(Canvas atlas, double x, double y) throws Exception {
        fx(() -> {
            atlas.getOnMousePressed()
                    .handle(
                            mouse(
                                    MouseEvent.MOUSE_PRESSED,
                                    x,
                                    y,
                                    MouseButton.PRIMARY,
                                    true,
                                    false));
            atlas.getOnMouseReleased()
                    .handle(
                            mouse(
                                    MouseEvent.MOUSE_RELEASED,
                                    x,
                                    y,
                                    MouseButton.PRIMARY,
                                    false,
                                    false));
            return null;
        });
    }

    static DialogPane openDialog(String id) {
        return (DialogPane)
                Window.getWindows().stream()
                        .filter(Window::isShowing)
                        .map(Window::getScene)
                        .filter(Objects::nonNull)
                        .map(s -> s.lookup("#" + id))
                        .filter(Objects::nonNull)
                        .findFirst()
                        .orElseThrow();
    }

    static void confirmDialog(DialogPane pane) {
        var ok =
                pane.getButtonTypes().stream()
                        .filter(b -> b.getButtonData().isDefaultButton())
                        .findFirst()
                        .orElseThrow();
        ((Button) pane.lookupButton(ok)).fire();
    }

    @SuppressWarnings("unchecked")
    static Map<String, GlyphBanks.Point> draftPixelPositions(BanksTab tab) throws Exception {
        var field = BanksTab.class.getDeclaredField("current");
        field.setAccessible(true);
        var draft = field.get(tab);
        var positions = draft.getClass().getDeclaredField("positions");
        positions.setAccessible(true);
        return Map.copyOf((Map<String, GlyphBanks.Point>) positions.get(draft));
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    static void selectBank(TabPane tabs, String address) throws Exception {
        await(() ->
                fx(() ->
                        tabs.lookup("#banks-tree") instanceof TreeView<?> tree
                                && tree.getRoot() != null
                                && !tree.isDisabled()
                                && findTreeItem(tree.getRoot(), address) != null));
        fx(() -> {
            var tree = (TreeView) tabs.lookup("#banks-tree");
            var item = findTreeItem(tree.getRoot(), address);
            assertNotNull(item, address);
            tree.getSelectionModel().select(item);
            return null;
        });
    }
}
