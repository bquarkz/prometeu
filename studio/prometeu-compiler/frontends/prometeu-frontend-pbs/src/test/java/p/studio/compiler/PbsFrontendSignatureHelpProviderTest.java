package p.studio.compiler;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import p.studio.compiler.services.*;

class PbsFrontendSignatureHelpProviderTest {
    private static FrontendDeclarationSnapshot snapshot(String text, int offset) {
        return snapshot(text, offset, "PROJECT");
    }

    private static FrontendDeclarationSnapshot snapshot(String text, int offset, String origin) {
        var source =
                new FrontendSourceDocument(
                        Path.of("main.pbs"),
                        text,
                        origin,
                        "main.pbs",
                        "pbs",
                        false,
                        new FrontendEditorialContext(null, null, null),
                        List.of(),
                        "",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        return new FrontendDeclarationSnapshot(
                new FrontendHighlightSnapshot(source, List.of(source), "test"), offset, true);
    }

    @Test
    void returnsParameterForLocalCall() {
        String text = "fn foo(a: int, b: int) {} fn main() { foo(1, ); }";
        var result =
                new PbsFrontendSignatureHelpProvider()
                        .resolve(
                                snapshot(text, text.indexOf("1, ") + 3),
                                FrontendSignatureHelpReason.EXPLICIT,
                                () -> false);
        assertTrue(result.available());
        assertFalse(result.signatures().isEmpty());
        assertEquals(1, result.activeParameter());
        assertTrue(result.activeSignature().isEmpty());
    }

    @Test
    void missingArgumentsKeepTheirPositionsForSignatureHelp() {
        var source =
                """
                fn first<A, B>(a: A, b: B) -> A { return a; }
                fn take(first: int, mid: bool, last: str) {}
                fn caller() {
                """;
        assertEquals(1, helpAtCaret(source + "take(,|); }").activeParameter());
        for (var call :
                List.of(
                        "take(1,,|); }",
                        "take(1,,|; }",
                        "take(,true,|); }",
                        "take(first<int, bool>(1, true),,|); }")) {
            var result = helpAtCaret(source + call);
            assertEquals(2, result.activeParameter(), call);
            assertEquals(1, result.signatures().size(), call);
            assertFalse(result.complete(), call);
        }
    }

    @Test
    void doesNotShowSignatureHelpInCallableDeclarations() {
        for (var declaration :
                List.of(
                        "fn take(first: int, |mid: bool) {}",
                        "fn take<T>(first: T, |mid: bool) {}",
                        "declare struct Point(pub x: int) { ctor named(|x: int) { this.x = x; } }",
                        "declare struct Point(|pub x: int);")) {
            var result = helpAtCaret(declaration);
            assertTrue(result.signatures().isEmpty(), declaration);
            assertTrue(result.callRange().isEmpty(), declaration);
        }
    }

    @Test
    void recoveredCallStopsAtTheNextStatement() {
        var source = "fn take(first: int, next: int) {} fn caller() { take(1,\n";
        var draft = source + "    |let next = 1; }";
        var active = helpAtCaret(draft);
        assertEquals(1, active.activeParameter());
        assertEquals(draft.indexOf('|'), active.callRange().orElseThrow().endUtf16());
        for (var suffix : List.of("let next = |1; }", "let next = 1; |}")) {
            var result = helpAtCaret(source + suffix);
            assertTrue(result.signatures().isEmpty(), suffix);
            assertTrue(result.callRange().isEmpty(), suffix);
        }
    }

    private static final String CLAMP_SIGNATURE = "clamp(value: int, low: int, high: int) -> int";

    @Test
    void showsSiblingSignatureWhileTypingAnIncompleteCall() {
        var sibling = clampDeclaration("math.pbs", CLAMP_SIGNATURE);
        for (String arguments : List.of("", "1,")) {
            var result = clampHelp(arguments, List.of(CLAMP_SIGNATURE), List.of(sibling));

            assertTrue(result.available());
            assertFalse(result.complete());
            assertEquals(1, result.signatures().size(), result.toString());
            assertEquals(CLAMP_SIGNATURE, result.signatures().getFirst().label());
            assertEquals(arguments.isEmpty() ? 0 : 1, result.activeParameter());
        }
    }

    @Test
    void doesNotSuggestAmbiguousSiblingDeclarations() {
        var sibling = clampDeclaration("math.pbs", CLAMP_SIGNATURE);
        var duplicate = clampDeclaration("duplicate.pbs", CLAMP_SIGNATURE);
        var result = clampHelp("1,", List.of(CLAMP_SIGNATURE), List.of(sibling, duplicate));

        assertTrue(result.available());
        assertFalse(result.complete());
        assertTrue(result.signatures().isEmpty(), result.toString());
    }

    @Test
    void doesNotSuggestDuplicateBarrelEntries() {
        var sibling = clampDeclaration("math.pbs", CLAMP_SIGNATURE);
        var result = clampHelp("1,", List.of(CLAMP_SIGNATURE, CLAMP_SIGNATURE), List.of(sibling));

        assertTrue(result.available());
        assertFalse(result.complete());
        assertTrue(result.signatures().isEmpty(), result.toString());
    }

    @Test
    void keepsDistinctSiblingOverloadsWhileTypingAnIncompleteCall() {
        String shorterSignature = "clamp(value: int) -> int";
        var sibling = clampDeclaration("math.pbs", CLAMP_SIGNATURE);
        var overload = clampDeclaration("overload.pbs", shorterSignature);
        var result =
                clampHelp(
                        "1,",
                        List.of(CLAMP_SIGNATURE, shorterSignature),
                        List.of(sibling, overload));

        assertTrue(result.available());
        assertFalse(result.complete());
        assertTrue(result.activeSignature().isEmpty());
        assertEquals(1, result.activeParameter());
        assertEquals(2, result.signatures().size());
        assertEquals(
                Set.of(CLAMP_SIGNATURE, shorterSignature),
                result.signatures().stream()
                        .map(FrontendSignature::label)
                        .collect(Collectors.toSet()));
    }

    private static FrontendSourceDocument clampDeclaration(String path, String signature) {
        return new FrontendSourceDocument(
                Path.of(path),
                "fn " + signature + " { return value; }",
                "PROJECT",
                path,
                "pbs",
                false,
                new FrontendEditorialContext(null, null, null),
                List.of(),
                "",
                "demo",
                List.of(),
                FrontendSourceRole.SOURCE);
    }

    private static FrontendSignatureHelpResult clampHelp(
            String arguments, List<String> exports, List<FrontendSourceDocument> siblings) {
        var barrelText = new StringBuilder("mod fn run();\n");
        for (String export : exports) barrelText.append("mod fn ").append(export).append(";\n");
        var barrel =
                new FrontendSourceDocument(
                        Path.of("mod.barrel"),
                        barrelText.toString(),
                        "PROJECT",
                        "mod.barrel",
                        "pbs",
                        false,
                        new FrontendEditorialContext(null, null, null),
                        List.of(),
                        "",
                        "demo",
                        List.of(),
                        FrontendSourceRole.MODULE_SURFACE);
        String text = "fn run() {\n    clamp(" + arguments + ")\n    let next = 2;\n}";
        var live = snapshot(text, 0).sources().document();
        var sources = new ArrayList<>(siblings);
        sources.add(live);
        sources.add(barrel);
        var request =
                new FrontendDeclarationSnapshot(
                        new FrontendHighlightSnapshot(live, sources, "test"),
                        text.lastIndexOf(')'),
                        true);
        return new PbsFrontendSignatureHelpProvider()
                .resolve(
                        request,
                        arguments.isEmpty()
                                ? FrontendSignatureHelpReason.AUTOMATIC
                                : FrontendSignatureHelpReason.UPDATE,
                        () -> false);
    }

    @Test
    void ignoresCommasInNestedCall() {
        String text =
                "fn foo(a: int, b: int) {} fn bar(a: int, b: int) {} fn main() { foo(bar(1, 2), ); }";
        var result =
                new PbsFrontendSignatureHelpProvider()
                        .resolve(
                                snapshot(text, text.indexOf("2), ") + 4),
                                FrontendSignatureHelpReason.EXPLICIT,
                                () -> false);
        assertFalse(result.signatures().isEmpty());
        assertEquals(1, result.activeParameter());
    }

    @Test
    void doesNotShowInsideStringOrComment() {
        String text = "fn foo(a: int) {} fn main() { foo(\"hello, world\"); /* comment, */ }";
        var provider = new PbsFrontendSignatureHelpProvider();
        assertTrue(
                provider.resolve(
                                snapshot(text, text.indexOf("world")),
                                FrontendSignatureHelpReason.EXPLICIT,
                                () -> false)
                        .signatures()
                        .isEmpty());
        assertTrue(
                provider.resolve(
                                snapshot(text, text.indexOf("comment") + 3),
                                FrontendSignatureHelpReason.EXPLICIT,
                                () -> false)
                        .signatures()
                        .isEmpty());
    }

    @Test
    void carriesDocumentationFromTheFunctionDeclaration() {
        String text =
                "[Doc(markdown = \"\"\"Runs the program.\"\"\")] fn run(a: int) {} fn main() { run(1); }";
        var result =
                new PbsFrontendSignatureHelpProvider()
                        .resolve(
                                snapshot(text, text.lastIndexOf("run(") + 4),
                                FrontendSignatureHelpReason.EXPLICIT,
                                () -> false);
        assertEquals("Runs the program.", result.signatures().getFirst().documentation());
    }

    @Test
    void countsCommasAfterSupplementaryUnicode() {
        String text = "fn foo(a: int, b: int) {} fn main() { foo(\"😀\", ); }";
        var result =
                new PbsFrontendSignatureHelpProvider()
                        .resolve(
                                snapshot(text, text.indexOf(", );") + 2),
                                FrontendSignatureHelpReason.EXPLICIT,
                                () -> false);
        assertEquals(1, result.activeParameter());
    }

    @Test
    void countsNestedBracketCommasAsOneArgument() {
        String text = "fn foo(a: int, b: int) {} fn main() { foo([1, 2], ); }";
        var result =
                new PbsFrontendSignatureHelpProvider()
                        .resolve(
                                snapshot(text, text.indexOf("], ") + 3),
                                FrontendSignatureHelpReason.EXPLICIT,
                                () -> false);
        assertEquals(1, result.activeParameter());
    }

    @Test
    void suppressesConstructorsAndDocumentationForAnAmbiguousOwner() {
        var source =
                """
                [Doc(markdown = \"\"\"Only the first Position.\"\"\")]
                declare struct Position(pub value: int) {
                    ctor make(value: int) { this.value = value; }
                }
                declare struct Position(pub value: bool) {
                    ctor %s(value: bool) { this.value = value; }
                }
                """;
        for (var constructor : List.of("make", "other")) {
            for (var call : List.of("new Position(|1)", "new Position.make(|1)")) {
                var result =
                        helpAtCaret(
                                source.formatted(constructor) + "fn caller() { " + call + "; }");
                assertTrue(result.available());
                assertFalse(result.complete(), result.toString());
                assertTrue(result.signatures().isEmpty(), result.toString());
            }
        }
    }

    @Test
    void showsSpecializedSignaturesWhenAGenericCallIsTruncated() {
        var source =
                """
                fn choose<T>(value: T, enabled: bool) -> T { return value; }
                declare struct Position<T>(pub value: T) {
                    ctor make(value: T) { this.value = value; }
                }
                fn run() {
                """;
        for (var entry :
                Map.of(
                                "choose<array<int>>(|", "value: array<int>",
                                "choose<int>(1,|", "value: int",
                                "new Position<int>(|", "value: int",
                                "new Position<int>.make(|", "value: int",
                                "new Position<int>.make(|\nlet next = 1; }", "value: int")
                        .entrySet()) {
            var result = helpAtCaret(source + entry.getKey());
            assertTrue(result.available(), entry.getKey());
            assertFalse(result.complete(), entry.getKey());
            assertEquals(1, result.signatures().size(), entry.getKey());
            assertEquals(
                    entry.getValue(), result.signatures().getFirst().parameterLabels().getFirst());
        }
        assertEquals(1, helpAtCaret(source + "choose<int>(1,|").activeParameter());
        assertTrue(
                helpAtCaret(source + "new Position<int>.make(\nlet next = |1; }")
                        .signatures()
                        .isEmpty());
    }

    @Test
    void truncatedApplicationDoesNotBypassLocalShadowingOrTypeAmbiguity() {
        var shadowed =
                helpAtCaret(
                        "fn choose<T>(value: T) -> T { return value; } "
                                + "fn run(choose: Fn(int) -> int) { choose<int>(|");
        assertFalse(shadowed.complete());
        assertTrue(shadowed.signatures().isEmpty());

        var ambiguous =
                helpAtCaret(
                        "declare struct Position<T>() { ctor make(value: T) {} } "
                                + "declare struct Position<T>(); fn run() { new Position<int>.make(|");
        assertFalse(ambiguous.complete());
        assertTrue(ambiguous.signatures().isEmpty());
    }

    @Test
    void reportsAmbiguousGenericConstructorOwnersAsIncomplete() {
        var owner =
                """
                declare struct Position<T>(pub value: T) {
                    ctor make(value: T) { this.value = value; }
                }
                """;
        var conflictingOwner = "declare struct Position<T>(pub other: T);";
        for (var call : List.of("new Position<int>(|1)", "new Position<int>.make(|1)")) {
            var caller = "fn run() { " + call + "; }";
            var unique = helpAtCaret(owner + caller);
            assertTrue(unique.complete(), call);
            assertEquals(1, unique.signatures().size(), call);

            var ambiguous = helpAtCaret(owner + conflictingOwner + caller);
            assertTrue(ambiguous.available(), call);
            assertFalse(ambiguous.complete(), call);
            assertTrue(ambiguous.signatures().isEmpty(), call);
            assertTrue(ambiguous.callRange().isPresent(), call);
        }
    }

    @Test
    void unresolvedConstructorReceiverDoesNotFailSignatureHelp() {
        var withoutNew =
                helpAtCaret(
                        "declare struct Position() { ctor make(value: int) {} } "
                                + "fn run() { Position.make(|1); }");
        assertTrue(withoutNew.available());
        assertTrue(withoutNew.signatures().isEmpty());
    }

    @Test
    void namedConstructorsDoNotInstantiateMixins() {
        var result =
                helpAtCaret(
                        "declare mixin Position() { ctor make(value: int) {} } "
                                + "fn run() { new Position.make(|1); }");
        assertTrue(result.signatures().isEmpty());
    }

    @Test
    void hostOwnerInADifferentNamespaceDoesNotMakeAConstructorAmbiguous() {
        var source =
                """
                declare host Position { fn ping(); }
                declare struct Position() { ctor make(value: int) {} }
                fn run() { new Position.make(1); }
                """;
        var result =
                new PbsFrontendSignatureHelpProvider()
                        .resolve(
                                snapshot(
                                        source, source.indexOf("make(1") + "make(".length(), "SDK"),
                                FrontendSignatureHelpReason.EXPLICIT,
                                () -> false);
        assertTrue(result.complete(), result.toString());
        assertEquals(
                List.of("Position.make(value: int)"),
                result.signatures().stream().map(FrontendSignature::label).toList());
    }

    @Test
    void findsMemberAndConstructorSignatures() {
        String text =
                "declare struct Vec() { fn blend(dx: int, dy: int) -> int { return dx; } } fn frame(vec: Vec) { vec.blend(1, ); new Vec(); }";
        var provider = new PbsFrontendSignatureHelpProvider();
        var member =
                provider.resolve(
                        snapshot(text, text.lastIndexOf("blend(") + 9),
                        FrontendSignatureHelpReason.EXPLICIT,
                        () -> false);
        assertTrue(member.signatures().stream().anyMatch(s -> s.label().contains("blend(")));
        var constructor =
                provider.resolve(
                        snapshot(text, text.lastIndexOf("Vec(") + 4),
                        FrontendSignatureHelpReason.EXPLICIT,
                        () -> false);
        assertTrue(constructor.signatures().stream().anyMatch(s -> s.label().equals("Vec()")));
    }

    @Test
    void preservesLocalFunctionOverloads() {
        var text =
                "fn f() -> int { return 1; } fn f(x: int) -> int { return x; } fn test() { f(); }";
        var result =
                new PbsFrontendSignatureHelpProvider()
                        .resolve(
                                snapshot(text, text.lastIndexOf("f(") + 2),
                                FrontendSignatureHelpReason.EXPLICIT,
                                () -> false);
        assertEquals(2, result.signatures().size(), result.toString());
        assertTrue(result.activeSignature().isEmpty());
    }

    @Test
    void preservesMethodOverloads() {
        var text =
                "declare struct Probe() { fn value() -> int { return 1; } fn value() -> bool { return true; } } declare global data: Probe = new Probe(); fn f() { data.value(); }";
        var result =
                new PbsFrontendSignatureHelpProvider()
                        .resolve(
                                snapshot(text, text.lastIndexOf("value(") + 6),
                                FrontendSignatureHelpReason.EXPLICIT,
                                () -> false);
        assertEquals(2, result.signatures().size(), result.toString());
        assertTrue(result.activeSignature().isEmpty());
    }

    @Test
    void resolvesImportedAliasFromCapturedSources() {
        var source =
                new FrontendSourceDocument(
                        Path.of("core/math/main.pbs"),
                        "fn mix(value: int) -> int { return value; }",
                        "PROJECT",
                        "core/math/main.pbs",
                        "pbs",
                        false,
                        new FrontendEditorialContext(null, null, null),
                        List.of(),
                        "",
                        "demo",
                        List.of("math"),
                        FrontendSourceRole.SOURCE);
        var barrel =
                new FrontendSourceDocument(
                        Path.of("core/math/mod.barrel"),
                        "pub fn mix(value: int) -> int;",
                        "PROJECT",
                        "core/math/mod.barrel",
                        "pbs",
                        false,
                        new FrontendEditorialContext(null, null, null),
                        List.of(),
                        "",
                        "demo",
                        List.of("math"),
                        FrontendSourceRole.MODULE_SURFACE);
        var text = "import { mix as blend } from @demo:math; fn test() { blend(); }";
        var live = snapshot(text, 0).sources().document();
        var request =
                new FrontendDeclarationSnapshot(
                        new FrontendHighlightSnapshot(live, List.of(live, source, barrel), "test"),
                        text.lastIndexOf("blend(") + 6,
                        true);
        var result =
                new PbsFrontendSignatureHelpProvider()
                        .resolve(request, FrontendSignatureHelpReason.EXPLICIT, () -> false);
        assertEquals(1, result.signatures().size(), result.toString());
        assertTrue(result.signatures().getFirst().label().startsWith("blend(value: int)"));
    }

    @Test
    void ambiguousReceiverDoesNotSelectADeclarationAndMarksAnalysisIncomplete() {
        var text =
                "declare struct Probe() { fn value() -> int { return 1; } } declare struct Probe() { fn value() -> bool { return true; } } declare global data: Probe = new Probe(); fn f() { data.value(); }";
        var result =
                new PbsFrontendSignatureHelpProvider()
                        .resolve(
                                snapshot(text, text.lastIndexOf("value(") + 6),
                                FrontendSignatureHelpReason.EXPLICIT,
                                () -> false);
        assertFalse(result.complete(), result.toString());
        assertEquals(2, result.signatures().size(), result.toString());
    }

    @Test
    void unrelatedAmbiguousTypeDoesNotMakeFunctionIncomplete() {
        var text =
                "declare struct Probe() {} declare struct Probe() {} fn foo(x: int) {} fn f() { foo(); }";
        var result =
                new PbsFrontendSignatureHelpProvider()
                        .resolve(
                                snapshot(text, text.lastIndexOf("foo(") + 4),
                                FrontendSignatureHelpReason.EXPLICIT,
                                () -> false);
        assertTrue(result.complete(), result.toString());
        assertEquals(1, result.signatures().size());
    }

    @Test
    void returnsUtf16RangeForUnresolvedNestedCall() {
        var text = "fn foo(a: int) {} fn f() { foo(\"😀\", missing(1, 2)); }";
        int start = text.indexOf("missing(") + "missing".length();
        int end = text.indexOf(')', start);
        var result =
                new PbsFrontendSignatureHelpProvider()
                        .resolve(
                                snapshot(text, start + 1),
                                FrontendSignatureHelpReason.EXPLICIT,
                                () -> false);
        assertTrue(result.signatures().isEmpty());
        assertEquals(new FrontendSignatureHelpRange(start, end), result.callRange().orElseThrow());
    }

    @Test
    void returnsOuterCallRangeBeforeAndAfterInsertingAnUnresolvedCall() {
        String draft = "fn outer(value: int) {} fn test() { outer(); }";
        int open = draft.lastIndexOf('(');
        String nested = "missing()";
        String revised = draft.substring(0, open + 1) + nested + draft.substring(open + 1);
        int outerEnd = open + 1 + nested.length();
        var provider = new PbsFrontendSignatureHelpProvider();

        var initial =
                provider.resolve(
                        snapshot(draft, open + 1),
                        FrontendSignatureHelpReason.AUTOMATIC,
                        () -> false);
        assertEquals(
                new FrontendSignatureHelpRange(open, open + 1), initial.callRange().orElseThrow());

        var inner =
                provider.resolve(
                        snapshot(revised, outerEnd - 1),
                        FrontendSignatureHelpReason.UPDATE,
                        () -> false);
        assertTrue(inner.available());
        assertTrue(inner.signatures().isEmpty());
        assertEquals(
                new FrontendSignatureHelpRange(outerEnd - 2, outerEnd - 1),
                inner.callRange().orElseThrow());

        var outer =
                provider.resolve(
                        snapshot(revised, outerEnd),
                        FrontendSignatureHelpReason.UPDATE,
                        () -> false);
        assertEquals(
                new FrontendSignatureHelpRange(open, outerEnd), outer.callRange().orElseThrow());
        assertCompatibility(outer, "value: int", FrontendSignatureCompatibility.UNKNOWN);
    }

    @Test
    void distinguishesOverloadsUsingAnEnteredArgument() {
        var result =
                helpAtCaret(
                        "fn f(a: bool, b: int) {} fn f(a: int, b: bool) {} fn test(n: int) { f(n, |); }");
        assertEquals(1, result.activeParameter());
        assertTrue(result.activeSignature().isEmpty());
        assertCompatibility(result, "a: bool", FrontendSignatureCompatibility.INCOMPATIBLE);
        assertCompatibility(result, "a: int", FrontendSignatureCompatibility.COMPATIBLE);
    }

    @Test
    void keepsTheWholeArgumentWhenTheCaretMovesWithinACompleteCall() {
        var result =
                helpAtCaret("fn f(a: bool) {} fn f(a: int) {} fn test(n: int) { f(n |== 1); }");
        assertCompatibility(result, "a: int", FrontendSignatureCompatibility.INCOMPATIBLE);
        assertCompatibility(result, "a: bool", FrontendSignatureCompatibility.COMPATIBLE);
    }

    @Test
    void leavesAnUnresolvedArgumentUnknown() {
        var result = helpAtCaret("fn f(a: bool) {} fn f(a: int) {} fn test() { f(missing|); }");
        assertEquals(2, result.signatures().size());
        assertCompatibility(result, "a: bool", FrontendSignatureCompatibility.UNKNOWN);
        assertCompatibility(result, "a: int", FrontendSignatureCompatibility.UNKNOWN);
    }

    @Test
    void continuesUsingEarlierArgumentsDuringAnIncompleteExpression() {
        var result =
                helpAtCaret(
                        "fn f(a: int, b: int) {} fn f(a: bool, b: int) {} fn test() { f(1, 2 + |); }");
        assertEquals(1, result.activeParameter());
        assertCompatibility(result, "a: int", FrontendSignatureCompatibility.UNKNOWN);
        assertCompatibility(result, "a: bool", FrontendSignatureCompatibility.INCOMPATIBLE);
    }

    @Test
    void usesTheCompilerTupleShapeForOrdinaryCalls() {
        var result =
                helpAtCaret(
                        "fn f(a: bool, b: int) {} fn f(a: int, b: bool) {} fn test() { f((true, 2)|); }");
        assertEquals(0, result.activeParameter());
        assertCompatibility(result, "a: bool", FrontendSignatureCompatibility.COMPATIBLE);
        assertCompatibility(result, "a: int", FrontendSignatureCompatibility.INCOMPATIBLE);
    }

    @Test
    void classifiesMemberAndNamedConstructorCandidates() {
        var member =
                helpAtCaret(
                        "declare struct S() { fn f(a: int) {} fn f(a: bool) {} } fn test(s: S) { s.f(true|); }");
        assertCompatibility(member, "a: int", FrontendSignatureCompatibility.INCOMPATIBLE);
        assertCompatibility(member, "a: bool", FrontendSignatureCompatibility.COMPATIBLE);

        var constructor =
                helpAtCaret(
                        "declare struct S() { ctor make(a: int) {} ctor make(a: bool) {} } fn test() { new S.make(true|); }");
        assertCompatibility(constructor, "a: int", FrontendSignatureCompatibility.INCOMPATIBLE);
        assertCompatibility(constructor, "a: bool", FrontendSignatureCompatibility.COMPATIBLE);
    }

    private static FrontendSignatureHelpResult helpAtCaret(String source) {
        return new PbsFrontendSignatureHelpProvider()
                .resolve(
                        snapshot(source.replace("|", ""), source.indexOf('|')),
                        FrontendSignatureHelpReason.EXPLICIT,
                        () -> false);
    }

    private static void assertCompatibility(
            FrontendSignatureHelpResult result,
            String parameter,
            FrontendSignatureCompatibility expected) {
        var signature =
                result.signatures().stream()
                        .filter(candidate -> candidate.parameterLabels().contains(parameter))
                        .findFirst()
                        .orElseThrow(() -> new AssertionError(result));
        assertEquals(expected, signature.compatibility(), signature.label());
    }

    @Test
    void appliesExpectedInputTypeOfASingleCallable() {
        var result = helpAtCaret("fn f(value: long) {} fn test() { f(1|); }");
        assertCompatibility(result, "value: long", FrontendSignatureCompatibility.COMPATIBLE);

        var optional = helpAtCaret("fn f(value: optional int) {} fn test() { f(none|); }");
        assertCompatibility(
                optional, "value: optional int", FrontendSignatureCompatibility.COMPATIBLE);
    }

    @Test
    void doesNotInferArgumentTypeFromEachOverloadSeparately() {
        var result = helpAtCaret("fn f(value: int) {} fn f(value: long) {} fn test() { f(1|); }");
        assertCompatibility(result, "value: int", FrontendSignatureCompatibility.COMPATIBLE);
        assertCompatibility(result, "value: long", FrontendSignatureCompatibility.INCOMPATIBLE);
    }

    @Test
    void resolvesAShadowingFunctionValueFromTheLocalScope() {
        var result =
                helpAtCaret("fn f(value: int) {} fn test(f: Fn(str) -> void) { f(\"abc\"|); }");
        assertEquals(1, result.signatures().size(), result.toString());
        assertCompatibility(result, "str", FrontendSignatureCompatibility.COMPATIBLE);
    }

    @Test
    void doesNotTreatServiceOrShadowingScalarAsCallable() {
        var service =
                helpAtCaret("declare service f { fn method(value: int) {} } fn test() { f(1|); }");
        assertTrue(service.signatures().isEmpty(), service.toString());
        var scalar = helpAtCaret("fn f(value: int) {} fn test(f: int) { f(1|); }");
        assertTrue(scalar.signatures().isEmpty(), scalar.toString());
    }

    @Test
    void honoursCancellation() {
        assertThrows(
                CancellationException.class,
                () ->
                        new PbsFrontendSignatureHelpProvider()
                                .resolve(
                                        snapshot("", 0),
                                        FrontendSignatureHelpReason.EXPLICIT,
                                        () -> true));
    }
}
