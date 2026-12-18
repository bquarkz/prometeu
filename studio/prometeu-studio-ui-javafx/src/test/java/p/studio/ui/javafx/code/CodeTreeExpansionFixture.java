package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import javafx.scene.control.Button;
import javafx.scene.control.TextField;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeView;
import p.studio.ui.javafx.appearance.AppearanceContext;

public final class CodeTreeExpansionFixture {
    private CodeTreeExpansionFixture() {}

    public static void verify(AppearanceContext appearance) {
        final var tree = new TreeView<String>();
        final var updates = new ArrayList<List<String>>();
        final var controller =
                new CodeTreeExpansion<>(appearance, tree, "fixture", id -> id, null, updates::add);
        final var controls = controller.header(new TextField());
        final var expand = (Button) controls.lookup("#code-fixture-expand-all");
        final var collapse = (Button) controls.lookup("#code-fixture-collapse-all");
        final var parent = branch("parent", branch("child", new TreeItem<>("file")));
        final var first = branch(null, parent);
        controller.show(first, false);
        assertFalse(controller.isExpanded("parent"));
        assertFalse(controller.isExpanded("child"));
        expand.fire();
        assertEquals(List.of(List.of("parent", "child")), updates);
        parent.setExpanded(false);
        assertEquals(List.of("child"), updates.getLast());
        assertTrue(parent.getChildren().getFirst().isExpanded());

        final var filteredParent = branch("parent", new TreeItem<>("file"));
        filteredParent.setExpanded(true);
        controller.show(branch(null, filteredParent), true);
        collapse.fire();
        assertFalse(filteredParent.isExpanded());
        expand.fire();
        assertTrue(filteredParent.isExpanded());
        parent.setExpanded(true); // The former root no longer publishes disclosure events.
        assertEquals(2, updates.size());
        assertFalse(controller.isExpanded("parent"));
        assertTrue(controller.isExpanded("child"));

        controller.show(branch(null, new TreeItem<>("loading")), false);
        assertTrue(expand.isDisable());
        assertTrue(collapse.isDisable());
        assertTrue(controller.isExpanded("child"));
        controller.show(branch(null, branch("other", new TreeItem<>("file"))), false);
        expand.fire();
        assertEquals(List.of("child", "other"), updates.getLast());
        collapse.fire();
        assertEquals(List.of(), updates.getLast());
        assertFalse(controller.isExpanded("child"));
    }

    private static TreeItem<String> branch(String id, TreeItem<String> child) {
        final var branch = new TreeItem<>(id);
        branch.getChildren().add(child);
        return branch;
    }
}
