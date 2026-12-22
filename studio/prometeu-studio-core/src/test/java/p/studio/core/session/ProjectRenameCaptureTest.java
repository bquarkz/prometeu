package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import p.studio.api.session.ProjectLanguageService.Position;
import p.studio.core.project.SourceText;

final class ProjectRenameCaptureTest {
    @Test
    void positionRespectsLinesAndSurrogateBoundaries() {
        String text = "a😀b\r\nnext";
        assertEquals(1, ProjectRenameCapture.offset(text, new Position(0, 1)));
        assertEquals(-1, ProjectRenameCapture.offset(text, new Position(0, 2)));
        assertEquals(3, ProjectRenameCapture.offset(text, new Position(0, 3)));
        assertEquals(-1, ProjectRenameCapture.offset(text, new Position(0, 5)));
        assertEquals(6, ProjectRenameCapture.offset(text, new Position(1, 0)));
        assertEquals(-1, ProjectRenameCapture.offset(text, new Position(2, 0)));
    }

    @Test
    void mapsCrLfOffsetsToEditorText() {
        Assertions.assertEquals(4, ProjectRenameCapture.editorOffset("a\r\nb\r\nc", 6));
        Assertions.assertEquals("a\nb\nc", SourceText.editorText("a\r\nb\r\nc"));
    }
}
