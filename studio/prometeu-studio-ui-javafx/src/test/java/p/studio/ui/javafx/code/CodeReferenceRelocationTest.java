package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class CodeReferenceRelocationTest {
    @Test
    void relocatesOnlyAnUntouchedIdentifier() {
        assertEquals(5, CodeNavigation.relocateReference("use foo", "use foo", 5));
    }

    @Test
    void rejectsChangesToTheIdentifierOrItsBoundary() {
        assertEquals(-1, CodeNavigation.relocateReference("use foo", "use food", 5));
        assertEquals(-1, CodeNavigation.relocateReference("use foo", "use bar", 5));
    }

    @Test
    void relocatesAcrossChangesOutsideTheIdentifier() {
        assertEquals(9, CodeNavigation.relocateReference("use foo", "long use foo", 4));
        assertEquals(4, CodeNavigation.relocateReference("use foo end", "use foo end!", 4));
    }
}
