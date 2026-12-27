package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.Position;
import p.studio.api.session.ProjectHighlightSource;
import p.studio.api.session.ProjectHighlightSourceRole;

class CodeNavigationTargetsTest {
    @Test
    void mapsCapturedOffsetsAcrossMixedLineEndingsAndRejectsSplitCharacters() {
        var source =
                new ProjectHighlightSource(
                        Path.of("source"),
                        "\ufeffa\r\n\ud83d\ude00\rb\n",
                        "PROJECT",
                        "source",
                        "test",
                        false,
                        null,
                        List.of(),
                        ProjectHighlightSourceRole.SOURCE,
                        Optional.of("source"),
                        Optional.of(new ProjectSourceReader.SolutionSource("source")),
                        Optional.empty());
        var targets = new CodeNavigationTargets();

        var first = targets.target(source, 1, 2, "");
        assertNotNull(first);
        assertEquals(new Position(0, 0), first.start());
        assertEquals(new Position(0, 1), first.end());

        var second = targets.target(source, 4, 6, "");
        assertNotNull(second);
        assertEquals(new Position(1, 0), second.start());
        assertEquals(new Position(1, 2), second.end());

        var last = targets.target(source, 7, 9, "");
        assertNotNull(last);
        assertEquals(new Position(2, 0), last.start());
        assertEquals(new Position(3, 0), last.end());
        assertNull(targets.target(source, 0, 2, ""));
        assertNull(targets.target(source, 3, 4, ""));
        assertNull(targets.target(source, 5, 6, ""));
    }
}
