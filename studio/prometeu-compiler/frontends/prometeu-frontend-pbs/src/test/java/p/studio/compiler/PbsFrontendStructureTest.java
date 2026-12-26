package p.studio.compiler;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import p.studio.compiler.services.FrontendDocumentSymbol;
import p.studio.compiler.services.FrontendStructureDocument;
import p.studio.compiler.services.FrontendStructureStatus;

class PbsFrontendStructureTest {
    @Test
    void structuralSelectionDoesNotReturnShiftedSpansAfterAnUnpairedSurrogate() {
        for (char unpaired : new char[] {'\uD800', '\uDC00'}) {
            var source = "// " + unpaired + "\nfn compute() -> int { return 12 + 34; }";
            int caret =
                    source.substring(0, source.indexOf("12") + 1)
                            .getBytes(StandardCharsets.UTF_8)
                            .length;
            var result =
                    PbsFrontendStructure.structuralSelection(
                            document("test.pbs", source, "PROJECT"), caret, caret, () -> false);
            assertEquals(FrontendStructureStatus.PARTIAL, result.status());
            assertTrue(result.items().isEmpty());
        }
    }

    @Test
    void structuralSelectionGrowsThroughExpressionsAndTheirOwners() {
        var source = "// 🌳\nfn update() { let value = outer([inner(123), 4]); }";
        int start =
                source.substring(0, source.indexOf("123")).getBytes(StandardCharsets.UTF_8).length;
        var provider = new PbsFrontendProvider().structuralSelectionProvider().orElseThrow();
        var result =
                provider.analyze(
                        document("test.pbs", source, "PROJECT"), start + 3, start, () -> false);
        assertEquals(FrontendStructureStatus.COMPLETE, result.status());
        var selections =
                result.items().stream()
                        .map(range -> slice(source, range.startOffset(), range.endOffset()))
                        .toList();
        assertEquals("(123)", selections.getFirst());
        assertTrue(selections.indexOf("inner(123)") < selections.indexOf("[inner(123), 4]"));
        assertTrue(selections.contains("outer([inner(123), 4])"));
        assertTrue(selections.contains("let value = outer([inner(123), 4]);"));
        assertEquals("fn update() { let value = outer([inner(123), 4]); }", selections.getLast());
    }

    @Test
    void structuralSelectionUsesContextAndValidatesPartialSourceAndByteBoundaries() {
        var barrel = document("mod.barrel", "pub fn update(value: int) -> int;", "PROJECT");
        var result = PbsFrontendStructure.structuralSelection(barrel, 17, 17, () -> false);
        assertEquals(FrontendStructureStatus.COMPLETE, result.status());
        var outer = result.items().getLast();
        assertEquals(barrel.text(), slice(barrel.text(), outer.startOffset(), outer.endOffset()));

        var sdk =
                document(
                        "test.pbs",
                        "declare builtin type Color(pub raw: long) { fn rgb() -> Color; }",
                        "SDK");
        int method = sdk.text().indexOf("rgb") + 1;
        var installed = PbsFrontendStructure.structuralSelection(sdk, method, method, () -> false);
        assertEquals(FrontendStructureStatus.COMPLETE, installed.status());
        assertTrue(
                installed.items().stream()
                        .map(range -> slice(sdk.text(), range.startOffset(), range.endOffset()))
                        .anyMatch("fn rgb() -> Color;"::equals));

        var partial = document("test.pbs", "// 🌳\nfn update() { let value = 123;", "PROJECT");
        int caret =
                partial.text()
                        .substring(0, partial.text().indexOf("123") + 1)
                        .getBytes(StandardCharsets.UTF_8)
                        .length;
        var broken = PbsFrontendStructure.structuralSelection(partial, caret, caret, () -> false);
        assertEquals(FrontendStructureStatus.PARTIAL, broken.status());
        var inner = broken.items().getFirst();
        assertEquals("123", slice(partial.text(), inner.startOffset(), inner.endOffset()));
        assertEquals(
                FrontendStructureStatus.FAILED,
                PbsFrontendStructure.structuralSelection(partial, 4, 4, () -> false).status());
        var checks = new AtomicInteger();
        assertThrows(
                CancellationException.class,
                () ->
                        PbsFrontendStructure.structuralSelection(
                                partial, caret, caret, () -> checks.incrementAndGet() > 5));
    }

    @Test
    void symbolsIncludeBarrelNamesAndRecoveredSourceDeclarations() {
        var barrel =
                document("mod.barrel", "pub fn update<T>(\n// note\nvalue: T\n) -> T;", "PROJECT");
        var symbols = PbsFrontendStructure.symbols(barrel, () -> false);
        assertEquals(FrontendStructureStatus.COMPLETE, symbols.status());
        assertEquals("update", symbols.items().getFirst().name());
        assertEquals("<T>(value: T) -> T", symbols.items().getFirst().detail());

        var broken = document("test.pbs", "// 🌳\nfn update() {} fn", "PROJECT");
        var partial = PbsFrontendStructure.symbols(broken, () -> false);
        assertEquals(FrontendStructureStatus.PARTIAL, partial.status());
        var symbol = partial.items().getFirst();
        assertEquals(
                "update", slice(broken.text(), symbol.selectionStart(), symbol.selectionEnd()));
    }

    @Test
    void documentSymbolsRetainFieldTypesMutabilityAndCallableSignatures() {
        var source =
                """
                declare struct Position(pub mut x: int, pub y: int) {
                    ctor named(value: int) {}
                    fn adjust(value: int, by: int) -> int { return value; }
                }
                """;
        var result =
                PbsFrontendStructure.symbols(document("test.pbs", source, "PROJECT"), () -> false);
        var members = result.items().getFirst().children();
        assertEquals("int", members.get(0).detail());
        assertTrue(members.get(0).mutable());
        assertFalse(members.get(1).mutable());
        assertEquals("(value: int)", members.get(2).detail());
        assertFalse(members.get(2).mutable());
        assertEquals("(value: int, by: int) -> int", members.get(3).detail());
    }

    @Test
    void selectsAuthoredNamesInErrorMixinAndImplementsSymbols() {
        var source =
                """
                // 🌳
                declare error Fault { Bad; Missing; }
                declare mixin Root;
                declare contract Marker {}
                sealed implements Marker for Root using value {}
                implements<Marker> Marker<Marker> for Root using value {}
                declare error Repeated { Repeated; Repeated; }
                """;
        var result =
                PbsFrontendStructure.symbols(document("test.pbs", source, "PROJECT"), () -> false);
        var fault = result.items().getFirst();
        assertSelectedName(source, fault);
        assertEquals(2, fault.children().size());
        fault.children().forEach(symbol -> assertSelectedName(source, symbol));

        assertSelectedName(source, result.items().get(1));
        var sealed = result.items().get(3);
        assertSelectedName(source, sealed);
        assertEquals(
                source.substring(0, source.indexOf("Marker for"))
                        .getBytes(StandardCharsets.UTF_8)
                        .length,
                sealed.selectionStart());

        var generic = result.items().get(4);
        assertEquals("Marker", slice(source, generic.selectionStart(), generic.selectionEnd()));
        assertEquals(
                source.substring(0, source.indexOf("Marker<Marker>"))
                        .getBytes(StandardCharsets.UTF_8)
                        .length,
                generic.selectionStart());
        var ambiguous = result.items().get(5);
        assertTrue(
                ambiguous.children().stream()
                        .allMatch(symbol -> symbol.selectionStart() == symbol.selectionEnd()));
    }

    private static void assertSelectedName(String source, FrontendDocumentSymbol symbol) {
        assertEquals(symbol.name(), slice(source, symbol.selectionStart(), symbol.selectionEnd()));
    }

    @Test
    void retainsFoldingIdentityAcrossLineShiftsAndRejectsDuplicateRegions() {
        var code =
                """
                // first
                // second 🌳
                fn update() {
                    if true {
                        return;
                    }
                    if false {
                        return;
                    }
                }
                """;
        var first =
                PbsFrontendStructure.folding(document("test.pbs", code, "PROJECT"), () -> false);
        var shifted =
                PbsFrontendStructure.folding(
                        document("test.pbs", "\n\n" + code, "PROJECT"), () -> false);
        assertEquals(FrontendStructureStatus.COMPLETE, first.status());
        var comment =
                first.items().stream()
                        .filter(region -> region.startOffset() == 0)
                        .findFirst()
                        .orElseThrow();
        assertTrue(comment.identity().isEmpty());
        assertEquals(
                "// first\n// second 🌳", slice(code, comment.startOffset(), comment.endOffset()));

        var function =
                first.items().stream()
                        .filter(region ->
                                slice(code, region.startOffset(), region.endOffset())
                                        .startsWith("fn update()"))
                        .findFirst()
                        .orElseThrow();
        assertTrue(function.identity().isPresent());
        var moved =
                shifted.items().stream()
                        .filter(region -> region.identity().equals(function.identity()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(function.startOffset() + 2, moved.startOffset());

        var nested =
                first.items().stream()
                        .filter(region ->
                                slice(code, region.startOffset(), region.endOffset())
                                        .equals("{\n        return;\n    }"))
                        .toList();
        assertEquals(2, nested.size());
        assertTrue(nested.stream().allMatch(region -> region.identity().isEmpty()));
    }

    @Test
    void declaredFoldIdentityRequiresMatchingOwnerAndContents() {
        var prefix =
                """
                declare struct %s() {
                    fn update() {
                        %s
                    }
                }
                """;
        var first = methodIdentity(prefix.formatted("Original", "return;"));
        assertNotEquals(first, methodIdentity(prefix.formatted("Replacement", "return;")));
        assertNotEquals(first, methodIdentity(prefix.formatted("Original", "let x = 1;")));
    }

    private static String methodIdentity(String source) {
        return PbsFrontendStructure.folding(document("test.pbs", source, "PROJECT"), () -> false)
                .items()
                .stream()
                .filter(region ->
                        slice(source, region.startOffset(), region.endOffset())
                                .startsWith("fn update()"))
                .findFirst()
                .orElseThrow()
                .identity()
                .orElseThrow();
    }

    @Test
    void overloadedDeclarationNamesAreNotFoldingIdentities() {
        var source =
                """
                fn update(value: int) {
                    return;
                }
                fn update(value: str) {
                    return;
                }
                """;
        var declarations =
                PbsFrontendStructure.folding(document("test.pbs", source, "PROJECT"), () -> false)
                        .items()
                        .stream()
                        .filter(region ->
                                slice(source, region.startOffset(), region.endOffset())
                                        .startsWith("fn update("))
                        .toList();
        assertEquals(2, declarations.size());
        assertTrue(declarations.stream().allMatch(region -> region.identity().isEmpty()));
    }

    @Test
    void unfinishedDocBlockHasPartialRangeAndNoIdentity() {
        var text = "[Doc(markdown = \"\"\"\nparagraph 🌳";
        var result =
                PbsFrontendStructure.folding(document("test.pbs", text, "PROJECT"), () -> false);
        assertEquals(FrontendStructureStatus.PARTIAL, result.status());
        assertTrue(
                result.items().stream()
                        .anyMatch(region ->
                                region.identity().isEmpty()
                                        && slice(text, region.startOffset(), region.endOffset())
                                                .equals("\"\"\"\nparagraph 🌳")));
    }

    @Test
    void frontendChecksCancellation() {
        var input = document("test.pbs", "fn foo() {}", "SDK");
        assertThrows(
                CancellationException.class, () -> PbsFrontendStructure.symbols(input, () -> true));
        assertThrows(
                CancellationException.class, () -> PbsFrontendStructure.folding(input, () -> true));
    }

    private static FrontendStructureDocument document(String path, String text, String origin) {
        return new FrontendStructureDocument(Path.of(path), text, origin, false);
    }

    private static String slice(String text, int start, int end) {
        return new String(
                text.getBytes(StandardCharsets.UTF_8), start, end - start, StandardCharsets.UTF_8);
    }
}
