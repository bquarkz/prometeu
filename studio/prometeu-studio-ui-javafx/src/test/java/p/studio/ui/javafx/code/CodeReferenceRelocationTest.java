package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import p.studio.language.api.ReferenceLocation;

class CodeReferenceRelocationTest {
    private static Optional<ReferenceLocation> origin(int start, int end) {
        return Optional.of(new ReferenceLocation(Path.of("source"), start, end));
    }

    @Test
    void refreshesUnchangedTextWithoutAnOriginRange() {
        assertEquals(
                5,
                Objects.requireNonNull(
                                CodeNavigation.relocateReference(
                                        "use foo", "use foo", 5, Optional.empty()))
                        .offset());
        assertNull(
                CodeNavigation.relocateReference("use foo", "long use foo", 5, Optional.empty()));
    }

    @Test
    void retainsTheWholeIdentifierAcrossEditsOutsideIt() {
        String original = "use 𐐀-name";
        String changed = "long " + original;
        var relocated =
                CodeNavigation.relocateReference(
                        original, changed, 6, origin(4, original.length()));
        assertNotNull(relocated);
        assertEquals(11, relocated.offset());
        assertEquals("𐐀-name", changed.substring(relocated.start(), relocated.end()));
        assertEquals(
                4,
                Objects.requireNonNull(
                                CodeNavigation.relocateReference(
                                        "use foo end", "use foo end!", 4, origin(4, 7)))
                        .offset());
    }

    @Test
    void canRefreshFromTheEndOfAConfirmedNameAtEof() {
        assertEquals(
                7,
                Objects.requireNonNull(
                                CodeNavigation.relocateReference(
                                        "use foo", "use foo", 7, Optional.empty()))
                        .offset());
        assertEquals(
                12,
                Objects.requireNonNull(
                                CodeNavigation.relocateReference(
                                        "use foo", "long use foo", 7, origin(4, 7)))
                        .offset());
        assertNull(CodeNavigation.relocateReference("use foo", "use foobar", 7, origin(4, 7)));
    }

    @Test
    void usesThePublishedRangeWhenPunctuationHasContextualMeaning() {
        String original = "left-right";
        String changed = "earlier-right";
        var relocated = CodeNavigation.relocateReference(original, changed, 5, origin(5, 10));
        assertNotNull(relocated);
        assertEquals("right", changed.substring(relocated.start(), relocated.end()));
        assertNull(CodeNavigation.relocateReference(original, changed, 5, origin(0, 10)));
    }

    @Test
    void rejectsChangesTouchingTheRangeAndInvalidUnicodePositions() {
        assertNull(CodeNavigation.relocateReference("use foo", "use foo-bar", 5, origin(4, 7)));
        assertNull(
                CodeNavigation.relocateReference("use foo-bar", "use foo-baz", 5, origin(4, 11)));
        assertNull(
                CodeNavigation.relocateReference("use 𐐀-name", "use 𐐀-name!", 5, origin(4, 11)));
    }
}
