package p.vfs.impl;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.vfs.api.VfsView;

class VfsViewTest {
    @TempDir Path root;

    @Test
    void rejectsChangedOrClosedBaselineWithoutOwningFilesystem() throws Exception {
        Files.writeString(root.resolve("a"), "one");
        try (var filesystem = LocalVfs.open(root)) {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (filesystem.snapshot().degraded() && System.nanoTime() < deadline)
                Thread.sleep(10);
            filesystem.refresh();
            var changes = new AtomicInteger();
            var view = new VfsView(filesystem, changes::incrementAndGet);
            assertTrue(view.isCurrent());
            Files.writeString(root.resolve("a"), "two changed");
            filesystem.refresh();
            assertFalse(view.isCurrent());
            view.close();
            view.close();
            assertFalse(view.isCurrent());
            assertNotNull(filesystem.snapshot());
        }
    }
}
