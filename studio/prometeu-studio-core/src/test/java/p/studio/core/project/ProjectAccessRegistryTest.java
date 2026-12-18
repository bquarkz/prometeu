package p.studio.core.project;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.automation.AutomationException;
import p.studio.api.automation.AutomationFailure;

class ProjectAccessRegistryTest {
    @TempDir Path root;

    @Test
    void exactOpenRootsIgnoreFocusAndDoNotAcquireManualAuthority() throws Exception {
        var registry = new ProjectAccessRegistry();
        Path first = Files.createDirectory(root.resolve("first")).toRealPath();
        Path second = Files.createDirectory(root.resolve("second")).toRealPath();
        var available = new AtomicBoolean(true);
        var registration =
                registry.register(
                        first,
                        () -> {
                            throw new AssertionError("Context does not acquire control");
                        },
                        available::get);
        registry.register(second, () -> () -> {}, () -> true);
        assertEquals(first, registry.requireOpenRoot(first));
        assertEquals(second, registry.requireOpenRoot(second));
        assertDenied(registry, first.resolve("src"));
        assertDenied(registry, Path.of("relative"));
        var alias = Files.createSymbolicLink(root.resolve("alias"), first);
        assertEquals(first, registry.requireOpenRoot(alias));
        available.set(false);
        assertDenied(registry, first);
        available.set(true);
        registration.unsubscribe();
        assertDenied(registry, first);
        assertEquals(second, registry.requireOpenRoot(second));
    }

    @Test
    void guardOnlyRegistrationIsNotAnOpenProject() {
        var registry = new ProjectAccessRegistry();
        registry.register(root, () -> () -> {});
        assertDenied(registry, root);
        assertNotNull(registry.enterManual(root.resolve("src")));
    }

    private void assertDenied(ProjectAccessRegistry registry, Path path) {
        assertEquals(
                AutomationFailure.Code.PROJECT_NOT_OPEN,
                assertThrows(AutomationException.class, () -> registry.requireOpenRoot(path))
                        .failure()
                        .code());
    }
}
