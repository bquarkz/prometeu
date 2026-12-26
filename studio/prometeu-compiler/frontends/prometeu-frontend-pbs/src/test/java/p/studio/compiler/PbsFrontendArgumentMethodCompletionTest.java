package p.studio.compiler;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.compiler.services.FrontendCompletionItem;
import p.studio.compiler.services.FrontendCompletionRequest;
import p.studio.compiler.services.FrontendCompletionTrigger;
import p.studio.compiler.services.FrontendEditorialContext;
import p.studio.compiler.services.FrontendHighlightSnapshot;
import p.studio.compiler.services.FrontendSourceDocument;
import p.studio.compiler.services.FrontendSourceRole;

class PbsFrontendArgumentMethodCompletionTest {
    @Test
    void filtersEachOverloadAndPreservesExistingParentheses() {
        var source =
                """
                declare struct Picker() {
                    fn pick() -> int { return 1; }
                    fn pick() -> bool { return true; }
                    fn pickOther() -> bool { return true; }
                }
                fn take(value: int) {}
                fn caller(picker: Picker) {
                """;
        var inserted = complete(source + "take(picker.pi|); }");
        assertEquals(
                List.of("pick() -> int"),
                inserted.stream().map(FrontendCompletionItem::detail).toList());
        assertEquals("pick()", inserted.getFirst().tab().text());
        var existing = complete(source + "take(picker.pi|()); }");
        assertEquals(
                List.of("pick() -> int"),
                existing.stream().map(FrontendCompletionItem::detail).toList());
        assertEquals("pick", existing.getFirst().tab().text());
    }

    @Test
    void preservesMethodsWhenTheArgumentDoesNotConstrainTheReceiverCall() {
        var source =
                """
                declare struct Picker() {
                    fn pick() -> int { return 1; }
                    fn pickOther() -> bool { return true; }
                }
                fn take(value: bool) {}
                fn caller(picker: Picker) {
                """;
        assertEquals(
                List.of("pick", "pickOther"),
                complete(source + "take(picker.pi|() == 1); }").stream()
                        .map(FrontendCompletionItem::label)
                        .sorted()
                        .toList());
    }

    @Test
    void doesNotSuggestAnOverloadThatCannotTakeExistingInvocationArguments() {
        var source =
                """
                declare struct Selector() {
                    fn choose(value: int) -> int { return value; }
                    fn choose(value: str) -> bool { return true; }
                }
                fn take(value: int) {}
                fn caller(selector: Selector) {
                """;
        assertEquals(List.of(), complete(source + "take(selector.cho|(\"str\")); }"));
        for (var value : List.of("1", "unknown")) {
            var choices = complete(source + "take(selector.cho|(" + value + ")); }");
            assertEquals(
                    List.of("choose(value: int) -> int"),
                    choices.stream().map(FrontendCompletionItem::detail).toList());
            assertEquals("choose", choices.getFirst().tab().text());
        }
    }

    @Test
    void usesSubstitutedAndUnknownReturnTypes() {
        var source =
                """
                declare struct Picker<T>(pub value: T) {
                    fn get() -> T { return this.value; }
                    fn getOther() -> bool { return true; }
                    fn getPending() -> Missing { return this.value; }
                }
                fn take(value: int) {}
                fn caller(intPicker: Picker<int>, boolPicker: Picker<bool>) {
                """;
        assertEquals(
                List.of("get", "getPending"),
                complete(source + "take(intPicker.ge|); }").stream()
                        .map(FrontendCompletionItem::label)
                        .sorted()
                        .toList());
        assertEquals(
                List.of("getPending"),
                complete(source + "take(boolPicker.ge|); }").stream()
                        .map(FrontendCompletionItem::label)
                        .toList());
    }

    @Test
    void filtersIntrinsicMethodsByTheirKnownReturnType() {
        var source =
                """
                fn takeInt(value: int) {}
                fn takeBool(value: bool) {}
                fn caller(value: optional int) {
                """;
        assertEquals(List.of(), complete(source + "takeInt(value.has|); }"));
        assertEquals(
                List.of("hasNone", "hasSome"),
                complete(source + "takeBool(value.has|); }").stream()
                        .map(FrontendCompletionItem::label)
                        .sorted()
                        .toList());
    }

    private List<FrontendCompletionItem> complete(String marked) {
        int caret = marked.indexOf('|');
        var target =
                new FrontendSourceDocument(
                        Path.of("main.pbs"),
                        marked.replace("|", ""),
                        "PROJECT",
                        "main.pbs",
                        "pbs",
                        false,
                        new FrontendEditorialContext(null, null, null),
                        List.of(),
                        "",
                        "project",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var request =
                new FrontendCompletionRequest(
                        new FrontendHighlightSnapshot(target, List.of(target), "snapshot"),
                        caret,
                        caret,
                        FrontendCompletionTrigger.EXPLICIT,
                        true);
        return new PbsFrontendCompletionProvider().complete(request, () -> false).items();
    }
}
