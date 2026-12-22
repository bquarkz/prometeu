package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import p.studio.api.session.ProjectLanguageService.Position;

class CodeReferenceChoiceTest {
    @Test
    void overloadsOnOneLineHaveDistinctColumnsAndDeclarationExcerpts() {
        var text = "fn run(x: int) {} fn run(x: bool) {}";
        var first = CodeNavigation.referenceChoiceLabel("main.pbs", text, new Position(0, 3));
        var second = CodeNavigation.referenceChoiceLabel("main.pbs", text, new Position(0, 21));
        assertNotEquals(first, second);
        assertTrue(first.contains(":1:4") && first.contains("run(x: int)"));
        assertTrue(second.contains(":1:22") && second.contains("run(x: bool)"));
    }
}
