package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.language.api.DocumentSymbol;

class CodeDocumentSymbolsTest {
    @Test
    void searchingForAMemberPreservesItsAncestorsAndDropsUnrelatedSiblings() {
        var jump = symbol("jump", 4, 8, List.of());
        var stop = symbol("stop", 9, 13, List.of());
        var player = symbol("Player", 0, 14, List.of(jump, stop));
        var terrain = symbol("Terrain", 15, 22, List.of());

        var filtered = CodeDocumentSymbols.filteredTree(List.of(player, terrain), "jump");
        assertEquals(1, filtered.size());
        assertEquals("Player", filtered.getFirst().name());
        assertEquals(List.of(jump), filtered.getFirst().children());
        assertEquals(
                List.of(player),
                CodeDocumentSymbols.filteredTree(List.of(player, terrain), "player"));
    }

    @Test
    void rejectsOffsetsInsideSupplementaryCharactersWhileKeepingValidSiblings() {
        var splitSurrogate = symbol("invalid", 1, 2, List.of());
        var valid = symbol("go", 3, 5, List.of());
        assertEquals(
                List.of(valid),
                CodeDocumentSymbols.validTree(List.of(splitSurrogate, valid), "😀\ngo"));
    }

    @Test
    void validatesAMutableFieldAndRendersItsDeclaredType() {
        var field = new DocumentSymbol("value", "FIELD", "int", 0, 5, 0, 5, List.of(), true);
        var validated = CodeDocumentSymbols.validTree(List.of(field), "value").getFirst();

        assertEquals(field, validated);
        assertEquals("value: int", CodeDocumentSymbols.declaration(validated));
    }

    private static DocumentSymbol symbol(
            String name, int start, int end, List<DocumentSymbol> children) {
        return new DocumentSymbol(name, "FUNCTION", "", start, end, start, end, children);
    }
}
