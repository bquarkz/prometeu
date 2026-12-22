package p.studio.language.api;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class CompletionContractTest {
    @Test
    void requestRejectsOffsetsInsideSurrogatePairs() {
        var source =
                new HighlightSource(Path.of("test.pbs"), "a😀b", "PROJECT", "test", "pbs", false);
        var snapshot = new HighlightSnapshot(source, List.of(source), "revision");
        assertThrows(
                IllegalArgumentException.class,
                () -> new CompletionRequest(snapshot, 2, 1, CompletionTrigger.EXPLICIT, true));
        assertThrows(
                IllegalArgumentException.class,
                () -> new CompletionRequest(snapshot, 1, 2, CompletionTrigger.EXPLICIT, true));
        assertEquals(
                3,
                new CompletionRequest(snapshot, 3, 3, CompletionTrigger.AUTOMATIC, true)
                        .caretUtf16());
    }

    @Test
    void resultCopiesCandidateList() {
        var items = new ArrayList<CompletionItem>();
        var edit = new CompletionEdit(0, 0, "x", 1);
        items.add(new CompletionItem("x", "x", "", edit, edit));
        var result = new CompletionResult(CompletionStatus.PARTIAL, 0, 0, items);
        items.clear();
        assertEquals(1, result.items().size());
        assertThrows(UnsupportedOperationException.class, () -> result.items().clear());
    }
}
