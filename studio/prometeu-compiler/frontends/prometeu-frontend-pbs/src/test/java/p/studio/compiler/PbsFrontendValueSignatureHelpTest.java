package p.studio.compiler;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.compiler.services.FrontendDeclarationSnapshot;
import p.studio.compiler.services.FrontendEditorialContext;
import p.studio.compiler.services.FrontendHighlightSnapshot;
import p.studio.compiler.services.FrontendSignatureHelpRange;
import p.studio.compiler.services.FrontendSignatureHelpReason;
import p.studio.compiler.services.FrontendSignatureHelpResult;
import p.studio.compiler.services.FrontendSourceDocument;
import p.studio.compiler.services.FrontendSourceRole;

class PbsFrontendValueSignatureHelpTest {
    @Test
    void showsTheFnTypeAndActiveParameterOfAGroupedValue() {
        var source = "fn run(cb: Fn(int, str) -> bool) { (cb)(1, |); }";
        var result = help(source);
        assertEquals(1, result.activeParameter());
        assertTrue(result.activeSignature().isEmpty());
        assertEquals(1, result.signatures().size());
        assertEquals("Fn(int, str) -> bool", result.signatures().getFirst().label());
        assertEquals(List.of("int", "str"), result.signatures().getFirst().parameterLabels());
        assertEquals(
                new FrontendSignatureHelpRange(source.indexOf("(1,"), source.indexOf('|')),
                result.callRange().orElseThrow());
    }

    @Test
    void scalarGroupingDoesNotSupplyASignature() {
        assertTrue(help("fn run(value: int) { (value)(|); }").signatures().isEmpty());
        assertTrue(help("fn run(value: int) { let same = (|value); }").callRange().isEmpty());
    }

    @Test
    void optionalPresenceMethodsHaveBooleanSignaturesWithNoParameters() {
        for (var method : List.of("hasSome", "hasNone")) {
            var result = help("fn run(value: optional int) { value." + method + "(|); }");
            assertEquals(1, result.signatures().size(), method);
            assertEquals(method + "() -> bool", result.signatures().getFirst().label());
            assertTrue(result.signatures().getFirst().parameterLabels().isEmpty());
        }
        assertTrue(help("fn run(value: int) { value.hasSome(|); }").signatures().isEmpty());
    }

    @Test
    void arrayClearShowsItsIndexButArrayLengthIsNotCallable() {
        var result = help("fn run(values: array<int>) { values.clear(|); }");
        assertEquals(1, result.signatures().size());
        assertEquals(
                List.of("index: int | long"), result.signatures().getFirst().parameterLabels());
        assertTrue(help("fn run(values: array<int>) { values.length(|); }").signatures().isEmpty());
    }

    private static FrontendSignatureHelpResult help(String marked) {
        int offset = marked.indexOf('|');
        var source =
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
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var snapshot = new FrontendHighlightSnapshot(source, List.of(source), "test");
        return new PbsFrontendSignatureHelpProvider()
                .resolve(
                        new FrontendDeclarationSnapshot(snapshot, offset, true),
                        FrontendSignatureHelpReason.EXPLICIT,
                        () -> false);
    }
}
