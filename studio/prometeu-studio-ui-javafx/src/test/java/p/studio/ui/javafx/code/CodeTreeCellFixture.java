package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.TreeCell;
import javafx.scene.layout.HBox;
import javafx.scene.shape.SVGPath;
import p.studio.api.project.ProjectBundledSources;
import p.studio.api.project.ProjectTarget;
import p.studio.ui.javafx.appearance.AppearanceContext;

public final class CodeTreeCellFixture {
    private CodeTreeCellFixture() {}

    public static void verify(AppearanceContext appearance) {
        final var all = EnumSet.allOf(CodeTreeCell.Status.class);
        final var cell =
                new CodeTreeCell<CodeTreeCell.Row>(appearance) {
                    @Override
                    protected Row describe(Row item) {
                        return item;
                    }
                };
        cell.updateItem(
                new CodeTreeCell.Row("Staged row", CodeIcon.FILE, all, List.of("Full description")),
                false);
        final var strip = (HBox) cell.getGraphic().lookup(".code-tree-statuses");
        assertEquals(
                List.of("error", "warning", "conflict", "modified", "read-only"),
                badgeNames(strip));
        final var shapes = new HashSet<String>();
        for (final var badge : strip.getChildren()) {
            shapes.add(((SVGPath) badge.lookup(".code-glyph")).getContent());
        }
        assertEquals(all.size(), shapes.size());
        assertTrue(cell.getAccessibleText().contains("Full description"));

        cell.updateItem(
                new CodeTreeCell.Row("Clean row", CodeIcon.FILES, Set.of(), List.of()), false);
        assertFalse(strip.isVisible());
        assertFalse(strip.isManaged());
        assertTrue(strip.getChildren().stream().noneMatch(Node::isManaged));
        assertEquals("Clean row", cell.getTooltip().getText());
        assertEquals("Clean row", cell.getAccessibleText());
        cell.updateItem(null, true);
        assertNull(cell.getText());
        assertNull(cell.getGraphic());
        assertNull(cell.getTooltip());
        assertNull(cell.getAccessibleText());

        final var summary = new CodeTreeCell.Issues(1, 0).add(new CodeTreeCell.Issues(0, 2));
        final var statuses = EnumSet.noneOf(CodeTreeCell.Status.class);
        final var details = new ArrayList<String>();
        summary.describe(appearance, statuses, details);
        assertEquals(EnumSet.of(CodeTreeCell.Status.ERROR, CodeTreeCell.Status.WARNING), statuses);
        assertEquals(List.of("Descendant errors: 1", "Descendant warnings: 2"), details);

        final var bundled =
                new CodeBundledSources(
                        appearance,
                        new ProjectBundledSources.Selection("fixture", 1, ProjectTarget.Game));
        final var scene = new Scene(bundled, 400, 250);
        bundled.showUnavailable();
        scene.getRoot().applyCss();
        scene.getRoot().layout();
        final var dependencyShapes = new HashSet<String>();
        for (final String name : List.of("SDK", "Core")) {
            final var root =
                    bundled.lookupAll(".tree-cell").stream()
                            .filter(TreeCell.class::isInstance)
                            .map(node -> (TreeCell<?>) node)
                            .filter(row -> name.equals(row.getText()))
                            .findFirst()
                            .orElseThrow();
            assertEquals(
                    List.of("error", "read-only"),
                    badgeNames((HBox) root.getGraphic().lookup(".code-tree-statuses")));
            assertTrue(root.getTooltip().getText().contains("This entry has an error"));
            assertFalse(root.getAccessibleText().contains("Descendant errors"));
            var graphic = root.getGraphic();
            var typeIcon = (SVGPath) graphic.lookup(".code-tree-icon");
            var lock = graphic.lookup(".code-tree-read-only .code-glyph");
            var label = graphic.lookup(".code-file-name");
            dependencyShapes.add(typeIcon.getContent());
            var center = label.localToScene(label.getBoundsInLocal()).getCenterY();
            assertEquals(
                    center,
                    typeIcon.localToScene(typeIcon.getBoundsInLocal()).getCenterY(),
                    3.0,
                    name + " icon alignment");
            assertEquals(
                    center,
                    lock.localToScene(lock.getBoundsInLocal()).getCenterY(),
                    3.0,
                    name + " lock alignment");
        }
        assertEquals(2, dependencyShapes.size(), "SDK and Core need distinct icons");
        assertNotEquals(
                CodeIcon.MODULE.glyph(appearance).getContent(),
                CodeIcon.DEPENDENCY_CORE.glyph(appearance).getContent());
        assertTrue(CodeIcon.DISCLOSURE.glyph(appearance).getContent().endsWith("Z"));
    }

    private static List<String> badgeNames(HBox strip) {
        return strip.getChildren().stream()
                .filter(Node::isVisible)
                .map(badge -> badge.getStyleClass().getLast().substring("code-tree-".length()))
                .toList();
    }
}
