package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class CodeNavigationOffsetTest {
    @Test
    void mapsExactCapturedTextToNormalizedDocument() {
        String text = "\ufeffá\r\n😀x";
        assertEquals(0, CodeLanguagePresentation.navigationOffset(text, 1));
        assertEquals(2, CodeLanguagePresentation.navigationOffset(text, 4));
        assertEquals(4, CodeLanguagePresentation.navigationOffset(text, 6));
        assertEquals(-1, CodeLanguagePresentation.navigationOffset(text, 0));
        assertEquals(-1, CodeLanguagePresentation.navigationOffset(text, 3));
        assertEquals(-1, CodeLanguagePresentation.navigationOffset(text, 5));
    }
}
