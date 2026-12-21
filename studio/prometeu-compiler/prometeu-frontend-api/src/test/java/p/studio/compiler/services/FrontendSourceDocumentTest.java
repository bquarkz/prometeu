package p.studio.compiler.services;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class FrontendSourceDocumentTest {
    @Test
    void locationCannotMixPathsOrExceedTheExactUtf8SourceRevision() {
        final Path path = Path.of("/virtual/stdlib/sdk/main.pbs");
        final String text = "// á 😀\r\nfn f() {}\r\n";
        final var context = new FrontendEditorialContext(null, null, null);
        final var source =
                new FrontendSourceDocument(
                        path, text, "bundled", "sdk/main.pbs", "pbs", true, context);
        final int bytes = text.getBytes(StandardCharsets.UTF_8).length;
        assertDoesNotThrow(() -> new FrontendDefinitionLocation(path, 0, bytes, source));
        assertThrows(
                IllegalArgumentException.class,
                () -> new FrontendDefinitionLocation(path, 0, bytes + 1, source));
        assertThrows(
                IllegalArgumentException.class,
                () -> new FrontendDefinitionLocation(Path.of("/other.pbs"), 0, 1, source));
        assertNotEquals(
                source.revision(),
                new FrontendSourceDocument(
                                path,
                                text.replace("\r\n", "\n"),
                                "bundled",
                                "sdk/main.pbs",
                                "pbs",
                                true,
                                context)
                        .revision());
    }

    @Test
    void moduleCoordinatesAreImmutableAndUnknownIsDistinctFromRoot() {
        var context = new FrontendEditorialContext(null, null, null);
        var segments = new ArrayList<>(List.of("graphics"));
        var source =
                new FrontendSourceDocument(
                        Path.of("/project/a.pbs"),
                        "",
                        "project",
                        "a.pbs",
                        "pbs",
                        false,
                        context,
                        List.of(),
                        "",
                        "game",
                        segments);
        segments.clear();
        assertEquals(List.of("graphics"), source.modulePath());
        assertThrows(UnsupportedOperationException.class, () -> source.modulePath().clear());
        var unknown =
                new FrontendSourceDocument(
                        Path.of("/project/a.pbs"), "", "project", "a.pbs", "pbs", false, context);
        assertNull(unknown.moduleProject());
        var root =
                new FrontendSourceDocument(
                        Path.of("/project/a.pbs"),
                        "",
                        "project",
                        "a.pbs",
                        "pbs",
                        false,
                        context,
                        List.of(),
                        "",
                        "game",
                        List.of());
        assertEquals("game", root.moduleProject());
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new FrontendSourceDocument(
                                Path.of("/project/a.pbs"),
                                "",
                                "project",
                                "a.pbs",
                                "pbs",
                                false,
                                context,
                                List.of(),
                                "",
                                null,
                                List.of("graphics")));
    }
}
