package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DependencyIndexInventoryTest {
    @Test
    void capturesOnlyAdmittedRootsAndInvalidatesOnChangeOrReadmission(@TempDir Path temp)
            throws Exception {
        var first = Files.createDirectory(temp.resolve("first"));
        var second = Files.createDirectory(temp.resolve("second"));
        var firstIndex = first.resolve("authoring-resources-v1.json");
        Files.writeString(firstIndex, "first");
        Files.writeString(second.resolve("authoring-resources-v1.json"), "not admitted");
        var roots = new AtomicReference<>(List.of(first));
        try (var inventory = new DependencyIndexInventory(roots::get)) {
            var captured = inventory.capture();
            assertEquals(1, captured.indices().size());
            assertEquals("first", captured.indices().getFirst().text());
            assertTrue(inventory.isCurrent(captured));
            Files.writeString(firstIndex, "updated");
            assertFalse(inventory.isCurrent(captured));
            var updated = inventory.capture();
            assertEquals("updated", updated.indices().getFirst().text());
            roots.set(List.of(second));
            assertFalse(inventory.isCurrent(updated));
            assertEquals("not admitted", inventory.capture().indices().getFirst().text());
        }
    }

    @Test
    void rejectsIndexSymlink(@TempDir Path temp) throws Exception {
        var root = Files.createDirectory(temp.resolve("root"));
        var outside = Files.writeString(temp.resolve("outside"), "secret");
        Files.createSymbolicLink(root.resolve("authoring-resources-v1.json"), outside);
        try (var inventory = new DependencyIndexInventory(() -> List.of(root))) {
            assertThrows(IOException.class, inventory::capture);
        }
    }
}
