package p.studio.ui.javafx.code;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DocumentationEditorialCatalogTest {
    private static ByteArrayInputStream input(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    @Test void stableIdentityDoesNotDependOnResourcePath() throws Exception {
        var first = DocumentationEditorialCatalog.load(input("guide=Guide|Studio|/p/studio/ui/javafx/documentation/first.md"),
                path -> input("# Guide\n\nUnique phrase"));
        var moved = DocumentationEditorialCatalog.load(input("guide=Guide|Studio|/p/studio/ui/javafx/documentation/moved.md"),
                path -> input("# Guide\n\nUnique phrase"));
        assertEquals(first, moved);
        assertEquals("guide", first.getFirst().id());
        assertTrue(first.getFirst().markdown().contains("Unique phrase"));
    }

    @Test void missingAndInvalidResourcesAreReported() {
        assertThrows(java.io.IOException.class, () -> DocumentationEditorialCatalog.load(
                input("guide=Guide|Studio|/p/studio/ui/javafx/documentation/missing.md"), path -> null));
        assertThrows(java.io.IOException.class, () -> DocumentationEditorialCatalog.load(
                input("guide=Guide|Studio|/outside.md"), path -> input("ignored")));
    }
}
