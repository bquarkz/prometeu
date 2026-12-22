package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import p.studio.editor.CodeTextSplice;

class CodeTextSpliceTest {
    @Test
    void preservesUnchangedTextAndSurrogateBoundaries() {
        check("abc", "aXc", 1, 2, "X");
        check("ab", "abc", 2, 2, "c");
        check("abc", "bc", 0, 1, "");
        check("a😀z", "a😁z", 1, 3, "😁");
        check("a😀z", "aXz", 1, 3, "X");
    }

    private void check(String before, String after, int start, int end, String inserted) {
        var edit = CodeTextSplice.between(before, after);
        assertEquals(new CodeTextSplice(start, end, inserted), edit);
        assertEquals(
                after,
                before.substring(0, edit.start()) + edit.inserted() + before.substring(edit.end()));
    }
}
