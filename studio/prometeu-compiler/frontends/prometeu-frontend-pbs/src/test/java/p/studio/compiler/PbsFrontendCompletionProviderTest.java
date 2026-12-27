package p.studio.compiler;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import p.studio.compiler.pbs.semantics.PbsEditorialCompletionCandidate;
import p.studio.compiler.pbs.semantics.PbsEditorialSymbolKind;
import p.studio.compiler.services.*;

class PbsFrontendCompletionProviderTest {
    private FrontendCompletionResult complete(String marked) {
        return complete(marked, FrontendCompletionTrigger.EXPLICIT);
    }

    private FrontendCompletionResult complete(String marked, FrontendCompletionTrigger trigger) {
        int offset = marked.indexOf('|');
        String text = marked.replace("|", "");
        var doc =
                new FrontendSourceDocument(
                        Path.of("main.pbs"),
                        text,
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
        return new PbsFrontendCompletionProvider()
                .complete(
                        new FrontendCompletionRequest(
                                new FrontendHighlightSnapshot(doc, List.of(doc), "v1"),
                                offset,
                                offset,
                                trigger,
                                true),
                        () -> false);
    }

    @Test
    void localAndReplacementInMiddle() {
        var result = complete("fn f(value: int) { val|ue; }");
        var item =
                result.items().stream()
                        .filter(i -> i.label().equals("value"))
                        .findFirst()
                        .orElseThrow();
        assertEquals(item.enter().endUtf16() + 2, item.tab().endUtf16());
        assertEquals("value", item.tab().text());
    }

    @Test
    void literalHasNoCandidates() {
        assertTrue(complete("fn f() { let x = \"abc|\"; }").items().isEmpty());
    }

    @Test
    void importedAliasVisibleButOtherModuleTypesHidden() {
        var c = new FrontendEditorialContext(null, null, null);
        var src =
                new FrontendSourceDocument(
                        Path.of("core/color/main.pbs"),
                        "declare builtin type Color() {} declare builtin type Hidden() {}",
                        "CORE",
                        "main.pbs",
                        "pbs",
                        true,
                        c,
                        List.of(),
                        "",
                        "core",
                        List.of("color"),
                        FrontendSourceRole.SOURCE);
        var barrel =
                new FrontendSourceDocument(
                        Path.of("core/color/mod.barrel"),
                        "pub struct Color; pub struct Hidden;",
                        "CORE",
                        "mod.barrel",
                        "pbs",
                        true,
                        c,
                        List.of(),
                        "",
                        "core",
                        List.of("color"),
                        FrontendSourceRole.MODULE_SURFACE);
        var text = "import { Color as Tint } from @core:color; fn f() { Ti; }";
        int caret = text.indexOf("Ti;") + 2;
        var doc =
                new FrontendSourceDocument(
                        Path.of("main.pbs"),
                        text,
                        "PROJECT",
                        "main.pbs",
                        "pbs",
                        false,
                        c,
                        List.of(),
                        "",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var result =
                new PbsFrontendCompletionProvider()
                        .complete(
                                new FrontendCompletionRequest(
                                        new FrontendHighlightSnapshot(
                                                doc, List.of(doc, src, barrel), "v1"),
                                        caret,
                                        caret,
                                        FrontendCompletionTrigger.EXPLICIT,
                                        true),
                                () -> false);
        assertTrue(result.items().stream().anyMatch(item -> item.label().equals("Tint")));
        assertFalse(result.items().stream().anyMatch(item -> item.label().equals("Hidden")));
    }

    @Test
    void localNamedAssetsRemainsVisible() {
        var result = complete("fn f(assets: int) { ass|; }");
        assertTrue(result.items().stream().anyMatch(item -> item.label().equals("assets")));
    }

    @Test
    void cancellationIsExplicit() {
        var text = "fn f() {}";
        var doc =
                new FrontendSourceDocument(
                        Path.of("main.pbs"),
                        text,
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
        var result =
                new PbsFrontendCompletionProvider()
                        .complete(
                                new FrontendCompletionRequest(
                                        new FrontendHighlightSnapshot(doc, List.of(doc), "v1"),
                                        0,
                                        0,
                                        FrontendCompletionTrigger.EXPLICIT,
                                        true),
                                () -> true);
        assertEquals(FrontendCompletionStatus.CANCELLED, result.status());
    }

    @Test
    void functionWithArgumentsPositionsCaretInsideParentheses() {
        var result = complete("fn compute(x: int) {} fn caller() { com|; }");
        var item =
                result.items().stream()
                        .filter(i -> i.label().equals("compute"))
                        .findFirst()
                        .orElseThrow();
        assertEquals("compute()", item.tab().text());
        assertEquals(item.tab().startUtf16() + "compute(".length(), item.tab().caretAfterUtf16());
    }

    @Test
    void includesAnItemForEachMemberOverload() {
        var result =
                complete(
                        """
                        declare service math {
                            fn clamp(value: int, min: int, max: int) -> int { return value; }
                            fn clamp(value: long, min: long, max: long) -> long { return value; }
                        }
                        fn caller() { math.cl|; }
                        """);
        var items = result.items();
        assertEquals(
                List.of(
                        "clamp(value: int, min: int, max: int) -> int",
                        "clamp(value: long, min: long, max: long) -> long"),
                items.stream().map(FrontendCompletionItem::detail).toList());
        assertNotEquals(items.getFirst().id(), items.getLast().id());
        for (var item : items) {
            assertEquals("clamp", item.label());
            assertEquals("clamp()", item.tab().text());
            assertEquals(item.tab().startUtf16() + "clamp(".length(), item.tab().caretAfterUtf16());
        }
    }

    @Test
    void zeroArgumentOverloadPositionsCaretAfterCall() {
        var result =
                complete(
                        """
                        fn compute() {}
                        fn compute(value: int) {}
                        fn caller() { comp|(); }
                        """);
        var items = result.items();
        assertEquals(2, items.size());
        for (var item : items) {
            assertEquals("compute", item.tab().text());
            int expected = item.tab().startUtf16() + "compute(".length();
            if (item.detail().startsWith("compute()")) expected++;
            assertEquals(expected, item.tab().caretAfterUtf16());
        }
    }

    @Test
    void automaticCompletionDoesNotOfferUnfilteredSuggestionsInsideCalls() {
        var source = "fn clamp(value: int, min: int, max: int) {} fn caller(lower: int) { ";
        for (var call : List.of("clamp(|); }", "clamp(1,|); }", "clamp(1, 0|); }"))
            assertTrue(
                    complete(source + call, FrontendCompletionTrigger.AUTOMATIC).items().isEmpty());

        assertTrue(
                complete(source + "clamp(1, |); }").items().stream()
                        .anyMatch(item -> item.label().equals("lower")));
        assertEquals(
                List.of("lower"),
                complete(source + "clamp(1, lo|); }", FrontendCompletionTrigger.AUTOMATIC)
                        .items()
                        .stream()
                        .map(FrontendCompletionItem::label)
                        .toList());
    }

    @Test
    void explicitArgumentCompletionUsesVisibleExpressionsOfTheExpectedType() {
        var result =
                complete(
                        """
                        declare const LIMIT: int = 4;
                        fn clamp(value: int, low: int, high: int) -> int { return value; }
                        fn threshold() -> int { return LIMIT; }
                        fn disabled() -> bool { return false; }
                        fn caller(lower: int, enabled: bool) {
                            let local = 1;
                            clamp(1, |);
                            let later = 2;
                        }
                        """);
        var labels = result.items().stream().map(FrontendCompletionItem::label).toList();
        assertTrue(
                labels.containsAll(List.of("LIMIT", "lower", "local", "threshold")),
                labels.toString());
        for (var invalid : List.of("declare", "fn", "let", "true", "later", "enabled", "disabled"))
            assertFalse(labels.contains(invalid), invalid);
        var function =
                result.items().stream()
                        .filter(item -> item.label().equals("threshold"))
                        .findFirst()
                        .orElseThrow();
        assertEquals("threshold()", function.tab().text());
        assertEquals("threshold()", function.enter().text());
    }

    @Test
    void argumentCompletionUsesTheOverloadThatMatchesEarlierArguments() {
        var result =
                complete(
                        """
                        fn choose(key: int, value: bool) {}
                        fn choose(key: bool, value: int) {}
                        fn caller(number: int, flag: bool) { choose(1, |); }
                        """);
        var labels = result.items().stream().map(FrontendCompletionItem::label).toList();
        assertTrue(labels.containsAll(List.of("flag", "true", "false")), labels.toString());
        assertFalse(labels.contains("number"));
    }

    @Test
    void missingArgumentsKeepTheirPositionsForCompletion() {
        var source =
                """
                fn first<A, B>(a: A, b: B) -> A { return a; }
                fn take(first: int, mid: bool, last: str) {}
                fn caller(number: int, flag: bool, name: str) {
                """;
        assertEquals(
                List.of("flag"),
                complete(source + "take(,|); }").items().stream()
                        .map(FrontendCompletionItem::label)
                        .filter(List.of("number", "flag", "name")::contains)
                        .toList());
        for (var call :
                List.of("take(1,,|); }", "take(1,,|; }", "take(first<int, int>(1, 2),,|); }")) {
            assertEquals(
                    List.of("name"),
                    complete(source + call).items().stream()
                            .map(FrontendCompletionItem::label)
                            .filter(List.of("number", "flag", "name")::contains)
                            .toList(),
                    call);
        }
    }

    @Test
    void knownArgumentsAfterAGapCanStillNarrowOverloads() {
        var result =
                complete(
                        """
                        fn take(first: int, mid: bool, last: str) {}
                        fn take(first: int, mid: str, last: int) {}
                        fn caller(number: int, name: str) { take(, true, |); }
                        """);
        var labels = result.items().stream().map(FrontendCompletionItem::label).toList();
        assertTrue(labels.contains("name"));
        assertFalse(labels.contains("number"));
    }

    @Test
    void followingArgumentsNarrowOverloadsWithoutConstrainingTheEditedArgument() {
        var source =
                """
                fn choose(value: int, key: bool) {}
                fn choose(value: str, key: int) {}
                fn predicate(left: bool, right: bool) -> bool { return left and right; }
                fn caller(valueNumber: int, valueText: str) {
                """;
        for (var call :
                List.of(
                        "choose(value|, true); }",
                        "choose(value|Text, true); }",
                        "choose(value|, predicate(true, false)); }")) {
            var result = complete(source + call);
            assertEquals(
                    List.of("valueNumber"),
                    result.items().stream().map(FrontendCompletionItem::label).toList(),
                    call);
            assertEquals("valueNumber", result.items().getFirst().tab().text());
        }
        assertEquals(
                List.of("valueText"),
                complete(source + "choose(value|, 1); }").items().stream()
                        .map(FrontendCompletionItem::label)
                        .toList());
    }

    @Test
    void completionKeepsOverloadsWhenFollowingArgumentsDoNotDistinguishThem() {
        var source =
                """
                fn choose(value: int, key: bool) {}
                fn choose(value: str, key: bool) {}
                fn caller(valueNumber: int, valueText: str) {
                """;
        for (var call :
                List.of(
                        "choose(value|, true); }",
                        "choose(value|, unknown); }",
                        "choose(value|, 1); }",
                        "choose(value|, ); }",
                        "choose(value|, 1 + ); }")) {
            assertEquals(
                    List.of("valueNumber", "valueText"),
                    complete(source + call).items().stream()
                            .map(FrontendCompletionItem::label)
                            .sorted()
                            .toList(),
                    call);
        }
    }

    @Test
    void knownFollowingArgumentCanNarrowAfterAnUnresolvedArgument() {
        var result =
                complete(
                        """
                        fn choose(value: int, middle: int, key: bool) {}
                        fn choose(value: str, middle: int, key: int) {}
                        fn caller(valueNumber: int, valueText: str) { choose(value|, , true); }
                        """);
        assertEquals(
                List.of("valueNumber"),
                result.items().stream().map(FrontendCompletionItem::label).toList());
    }

    @Test
    void followingArgumentsConstrainMembersOfAnIncompleteExpression() {
        var result =
                complete(
                        """
                        declare struct Pair(pub number: int, pub text: str);
                        fn choose(value: int, key: bool) {}
                        fn choose(value: str, key: int) {}
                        fn caller(pair: Pair) { choose(pair.|, true); }
                        """);
        assertEquals(
                List.of("number"),
                result.items().stream().map(FrontendCompletionItem::label).toList());
    }

    @Test
    void argumentCompletionInsertsACompatibleFunctionReferenceWithoutParentheses() {
        var result =
                complete(
                        """
                        fn transform(value: int) -> int { return value; }
                        fn transformText(value: str) -> str { return value; }
                        fn accept(mapper: Fn(int) -> int) {}
                        fn caller() { accept(trans|); }
                        """);
        assertEquals(
                List.of("transform"),
                result.items().stream().map(FrontendCompletionItem::label).toList());
        assertEquals("transform", result.items().getFirst().tab().text());
    }

    @Test
    void nestedExpressionsDoNotInheritTheOuterCallArgumentType() {
        var source =
                """
                fn check(value: bool) {}
                fn lookup(value: int) -> bool { return true; }
                fn caller(input: int, flag: bool) {
                """;
        assertEquals(
                List.of("input"),
                complete(source + "check(lookup(in|)); }").items().stream()
                        .map(FrontendCompletionItem::label)
                        .toList());
        assertEquals(
                List.of("input"),
                complete(source + "check(in| == 1); }").items().stream()
                        .map(FrontendCompletionItem::label)
                        .toList());
        assertEquals(
                List.of("input"),
                complete(source + "unknown(in|); }").items().stream()
                        .map(FrontendCompletionItem::label)
                        .toList());
    }

    @Test
    void nestedGroupsAndArraysKeepExpressionCompletionWithoutTheOuterType() {
        String source = "fn take(value: int) {} fn caller(number: int, flag: bool) { ";
        for (String expression : List.of("take((|)); }", "take([|]); }", "take((1, |)); }")) {
            var labels =
                    complete(source + expression).items().stream()
                            .map(FrontendCompletionItem::label)
                            .toList();
            assertTrue(labels.containsAll(List.of("number", "flag")), expression + labels);
            assertFalse(labels.contains("declare"), expression);
            assertFalse(labels.contains("return"), expression);
        }
    }

    @Test
    void functionValuesCanBeCalledAndHaveTypedArguments() {
        var call =
                complete(
                        "fn take(value: int) {} fn caller(callback: Fn() -> int) { take(callb|); }");
        assertEquals(
                List.of("callback"),
                call.items().stream().map(FrontendCompletionItem::label).toList());
        assertEquals("callback()", call.items().getFirst().tab().text());

        var source =
                """
                fn caller(cb: Fn(int) -> int, callbacks: array<Fn(int) -> int>, number: int, flag: bool) -> optional int {
                """;
        for (var expression :
                List.of(
                        "return some((cb)(|)); }",
                        "if let indexed = callbacks[0] { return some(indexed(|)); } return none; }")) {
            var labels =
                    complete(source + expression).items().stream()
                            .map(FrontendCompletionItem::label)
                            .toList();
            assertTrue(labels.contains("number"), labels.toString());
            assertFalse(labels.contains("flag"), expression);
            assertFalse(labels.contains("declare"), expression);
        }
    }

    @Test
    void knownCallsWithoutAnApplicableArgumentSlotHaveNoGeneralSuggestions() {
        String source =
                "fn reset() {} fn take(value: int, flag: bool) {} fn caller(number: int) { ";
        for (String expression : List.of("reset(|); }", "take(false, |); }", "take(1, true, |); }"))
            assertTrue(complete(source + expression).items().isEmpty(), expression);
    }

    @Test
    void memberCompletionFiltersFieldsOnlyForAWholeArgument() {
        String source =
                """
                declare struct Pair(pub number: int, pub flag: bool);
                fn take(value: int) {}
                fn caller(pair: Pair) {
                """;
        assertEquals(
                List.of("number"),
                complete(source + "take(pair.|); }").items().stream()
                        .map(FrontendCompletionItem::label)
                        .toList());
        assertEquals(
                List.of("flag", "number"),
                complete(source + "take((pair.|)); }").items().stream()
                        .map(FrontendCompletionItem::label)
                        .sorted()
                        .toList());
    }

    @Test
    void argumentsDoNotChangeCompletionInsideStringsOrLambdaBodies() {
        assertTrue(
                complete("fn take(value: str) {} fn caller() { take(\"te|xt\"); }")
                        .items()
                        .isEmpty());
        var lambda =
                complete(
                        "fn take(cb: Fn() -> int) {} fn caller() { take(fn []() -> int { ret| 1; }); }");
        assertEquals(
                List.of("return"),
                lambda.items().stream().map(FrontendCompletionItem::label).toList());
        assertEquals(
                List.of("declare"),
                complete("decl|").items().stream().map(FrontendCompletionItem::label).toList());
    }

    @Test
    void automaticCompletionPreservesEmptyMemberContext() {
        var result =
                complete(
                        "declare struct Point(pub x: int) {} fn f(p: Point) { p.|; }",
                        FrontendCompletionTrigger.AUTOMATIC);
        assertEquals(
                List.of("x"), result.items().stream().map(FrontendCompletionItem::label).toList());
    }

    @Test
    void existingParenthesesAreNotDuplicated() {
        var result = complete("fn compute(x: int) {} fn caller() { com|(); }");
        var item =
                result.items().stream()
                        .filter(i -> i.label().equals("compute"))
                        .findFirst()
                        .orElseThrow();
        assertEquals("compute", item.tab().text());
    }

    @Test
    void suggestsExportsInsideImport() {
        var c = new FrontendEditorialContext(null, null, null);
        var src =
                new FrontendSourceDocument(
                        Path.of("core/color/main.pbs"),
                        "declare builtin type Color() {}",
                        "CORE",
                        "main.pbs",
                        "pbs",
                        true,
                        c,
                        List.of(),
                        "",
                        "core",
                        List.of("color"),
                        FrontendSourceRole.SOURCE);
        var barrel =
                new FrontendSourceDocument(
                        Path.of("core/color/mod.barrel"),
                        "pub struct Color;",
                        "CORE",
                        "mod.barrel",
                        "pbs",
                        true,
                        c,
                        List.of(),
                        "",
                        "core",
                        List.of("color"),
                        FrontendSourceRole.MODULE_SURFACE);
        var text = "import { Col } from @core:color; fn f() {}";
        int caret = text.indexOf("Col") + 3;
        var doc =
                new FrontendSourceDocument(
                        Path.of("main.pbs"),
                        text,
                        "PROJECT",
                        "main.pbs",
                        "pbs",
                        false,
                        c,
                        List.of(),
                        "",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var result =
                new PbsFrontendCompletionProvider()
                        .complete(
                                new FrontendCompletionRequest(
                                        new FrontendHighlightSnapshot(
                                                doc, List.of(doc, src, barrel), "v1"),
                                        caret,
                                        caret,
                                        FrontendCompletionTrigger.EXPLICIT,
                                        true),
                                () -> false);
        assertTrue(result.items().stream().anyMatch(item -> item.label().equals("Color")));
    }

    @Test
    void existingParenthesesAfterSpacePositionCaretInside() {
        var result = complete("fn compute(x: int) {} fn caller() { com|pute (); }");
        var item =
                result.items().stream()
                        .filter(i -> i.label().equals("compute"))
                        .findFirst()
                        .orElseThrow();
        assertEquals("compute", item.tab().text());
        assertEquals(item.tab().startUtf16() + "compute (".length(), item.tab().caretAfterUtf16());
    }

    @Test
    void zeroArgumentFunctionPlacesCaretAfterCall() {
        var result = complete("fn compute() {} fn caller() { com|; }");
        var item =
                result.items().stream()
                        .filter(i -> i.label().equals("compute"))
                        .findFirst()
                        .orElseThrow();
        assertEquals(item.tab().startUtf16() + "compute()".length(), item.tab().caretAfterUtf16());
    }

    @Test
    void supplementaryCharacterDoesNotShiftReplacement() {
        var result = complete("// 😀 café\nfn f(value: int) { val|ue; }");
        var item =
                result.items().stream()
                        .filter(i -> i.label().equals("value"))
                        .findFirst()
                        .orElseThrow();
        assertEquals("// 😀 café\nfn f(value: int) { ".length(), item.tab().startUtf16());
    }

    @Test
    void memberCompletionRespectsFieldVisibility() {
        var result =
                complete(
                        "declare struct Point(secret: int, pub x: int) { fn move(n: int) {} } fn f(p: Point) { p.|; }");
        assertTrue(result.items().stream().anyMatch(item -> item.label().equals("x")));
        assertTrue(result.items().stream().anyMatch(item -> item.label().equals("move")));
        assertFalse(result.items().stream().anyMatch(item -> item.label().equals("secret")));
    }

    @Test
    void suggestsReexportedTypeInsideImport() {
        var c = new FrontendEditorialContext(null, null, null);
        var source =
                new FrontendSourceDocument(
                        Path.of("sdk/math/main.pbs"),
                        "declare struct Point(pub x: int) {}",
                        "SDK",
                        "main.pbs",
                        "pbs",
                        true,
                        c,
                        List.of(),
                        "",
                        "sdk",
                        List.of("math"),
                        FrontendSourceRole.SOURCE);
        var barrel =
                new FrontendSourceDocument(
                        Path.of("sdk/math/mod.barrel"),
                        "pub struct Point;",
                        "SDK",
                        "mod.barrel",
                        "pbs",
                        true,
                        c,
                        List.of(),
                        "",
                        "sdk",
                        List.of("math"),
                        FrontendSourceRole.MODULE_SURFACE);
        var facade =
                new FrontendSourceDocument(
                        Path.of("sdk/facade/use.pbs"),
                        "import { Point } from @sdk:math;",
                        "SDK",
                        "use.pbs",
                        "pbs",
                        true,
                        c,
                        List.of(),
                        "",
                        "sdk",
                        List.of("facade"),
                        FrontendSourceRole.SOURCE);
        var facadeBarrel =
                new FrontendSourceDocument(
                        Path.of("sdk/facade/mod.barrel"),
                        "pub struct Point;",
                        "SDK",
                        "mod.barrel",
                        "pbs",
                        true,
                        c,
                        List.of(),
                        "",
                        "sdk",
                        List.of("facade"),
                        FrontendSourceRole.MODULE_SURFACE);
        var text = "import { Poi } from @sdk:facade; fn f() {}";
        int caret = text.indexOf("Poi") + 3;
        var doc =
                new FrontendSourceDocument(
                        Path.of("main.pbs"),
                        text,
                        "PROJECT",
                        "main.pbs",
                        "pbs",
                        false,
                        c,
                        List.of(),
                        "",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var result =
                new PbsFrontendCompletionProvider()
                        .complete(
                                new FrontendCompletionRequest(
                                        new FrontendHighlightSnapshot(
                                                doc,
                                                List.of(doc, source, barrel, facade, facadeBarrel),
                                                "v1"),
                                        caret,
                                        caret,
                                        FrontendCompletionTrigger.EXPLICIT,
                                        true),
                                () -> false);
        assertTrue(result.items().stream().anyMatch(item -> item.label().equals("Point")));
    }

    @Test
    void hidesUnimportedTypeButAllowsMembersOfImportedFunctionResult() {
        var c = new FrontendEditorialContext(null, null, null);
        var source =
                new FrontendSourceDocument(
                        Path.of("sdk/factory/main.pbs"),
                        "declare struct Hidden(pub x: int) {} fn make() -> Hidden { return new Hidden(1); }",
                        "SDK",
                        "main.pbs",
                        "pbs",
                        true,
                        c,
                        List.of(),
                        "",
                        "sdk",
                        List.of("factory"),
                        FrontendSourceRole.SOURCE);
        var barrel =
                new FrontendSourceDocument(
                        Path.of("sdk/factory/mod.barrel"),
                        "pub fn make() -> Hidden;",
                        "SDK",
                        "mod.barrel",
                        "pbs",
                        true,
                        c,
                        List.of(),
                        "",
                        "sdk",
                        List.of("factory"),
                        FrontendSourceRole.MODULE_SURFACE);
        for (String receiver : List.of("new Hidden()", "make()")) {
            var text = "import { make } from @sdk:factory; fn f() { " + receiver + ".; }";
            int caret = text.indexOf(".;") + 1;
            var doc =
                    new FrontendSourceDocument(
                            Path.of("main.pbs"),
                            text,
                            "PROJECT",
                            "main.pbs",
                            "pbs",
                            false,
                            c,
                            List.of(),
                            "",
                            "demo",
                            List.of(),
                            FrontendSourceRole.SOURCE);
            var result =
                    new PbsFrontendCompletionProvider()
                            .complete(
                                    new FrontendCompletionRequest(
                                            new FrontendHighlightSnapshot(
                                                    doc, List.of(doc, source, barrel), "v1"),
                                            caret,
                                            caret,
                                            FrontendCompletionTrigger.EXPLICIT,
                                            true),
                                    () -> false);
            assertEquals(
                    receiver.equals("make()"),
                    result.items().stream().anyMatch(item -> item.label().equals("x")),
                    receiver);
        }
    }

    private FrontendCompletionResult colorImport(String marked) {
        return colorImport(marked, List.of("color"), FrontendCompletionTrigger.EXPLICIT);
    }

    private FrontendCompletionResult colorImport(
            String marked, List<String> module, FrontendCompletionTrigger trigger) {
        var c = new FrontendEditorialContext(null, null, null);
        var directory = Path.of("core", String.join("/", module));
        var source =
                new FrontendSourceDocument(
                        directory.resolve("main.pbs"),
                        "declare builtin type Color() {}",
                        "CORE",
                        "main.pbs",
                        "pbs",
                        true,
                        c,
                        List.of(),
                        "",
                        "core",
                        module,
                        FrontendSourceRole.SOURCE);
        var barrel =
                new FrontendSourceDocument(
                        directory.resolve("mod.barrel"),
                        "pub struct Color;",
                        "CORE",
                        "mod.barrel",
                        "pbs",
                        true,
                        c,
                        List.of(),
                        "",
                        "core",
                        module,
                        FrontendSourceRole.MODULE_SURFACE);
        int caret = marked.indexOf('|');
        var text = marked.replace("|", "");
        var doc =
                new FrontendSourceDocument(
                        Path.of("main.pbs"),
                        text,
                        "PROJECT",
                        "main.pbs",
                        "pbs",
                        false,
                        c,
                        List.of(),
                        "",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        return new PbsFrontendCompletionProvider()
                .complete(
                        new FrontendCompletionRequest(
                                new FrontendHighlightSnapshot(
                                        doc, List.of(doc, source, barrel), "v1"),
                                caret,
                                caret,
                                trigger,
                                true),
                        () -> false);
    }

    @Test
    void completesEmptyImportItem() {
        assertTrue(
                colorImport("import { | } from @core:color;").items().stream()
                        .anyMatch(i -> i.label().equals("Color")));
    }

    @Test
    void completesModuleReferencePrefix() {
        var result = colorImport("import { Color } from @co|;");
        var item =
                result.items().stream()
                        .filter(i -> i.label().equals("@core:color"))
                        .findFirst()
                        .orElseThrow();
        assertEquals("@core:color", item.tab().text());
    }

    @Test
    void suggestsSourceNameAtEmptyAliasWithoutSymbolsFromOtherScopes() {
        var result = colorImport("import { Color as | } from @core:color;");
        assertEquals(
                List.of("Color"),
                result.items().stream().map(FrontendCompletionItem::label).toList());
    }

    @Test
    void allowsPrefixOfAlias() {
        var result = colorImport("import { Color as Co| } from @core:color;");
        assertTrue(result.items().stream().anyMatch(i -> i.label().equals("Color")));
    }

    @Test
    void builtinPrivateMethodsAreNotCompleted() {
        var c = new FrontendEditorialContext(null, null, null);
        var source =
                new FrontendSourceDocument(
                        Path.of("core/color/main.pbs"),
                        "declare builtin type Color() { [SdkPrivate] fn rgb() -> Color; fn visible() -> Color; }",
                        "CORE",
                        "main.pbs",
                        "pbs",
                        true,
                        c,
                        List.of(),
                        "",
                        "core",
                        List.of("color"),
                        FrontendSourceRole.SOURCE);
        var barrel =
                new FrontendSourceDocument(
                        Path.of("core/color/mod.barrel"),
                        "pub struct Color;",
                        "CORE",
                        "mod.barrel",
                        "pbs",
                        true,
                        c,
                        List.of(),
                        "",
                        "core",
                        List.of("color"),
                        FrontendSourceRole.MODULE_SURFACE);
        var text = "import { Color } from @core:color; fn f(c: Color) { c.; }";
        int caret = text.indexOf("c.;") + 2;
        var doc =
                new FrontendSourceDocument(
                        Path.of("main.pbs"),
                        text,
                        "PROJECT",
                        "main.pbs",
                        "pbs",
                        false,
                        c,
                        List.of(),
                        "",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var result =
                new PbsFrontendCompletionProvider()
                        .complete(
                                new FrontendCompletionRequest(
                                        new FrontendHighlightSnapshot(
                                                doc, List.of(doc, source, barrel), "v1"),
                                        caret,
                                        caret,
                                        FrontendCompletionTrigger.EXPLICIT,
                                        true),
                                () -> false);
        assertTrue(result.items().stream().anyMatch(i -> i.label().equals("visible")));
        assertFalse(result.items().stream().anyMatch(i -> i.label().equals("rgb")));
    }

    @Test
    void declaresTheSameTriggersAsTheLanguageService() {
        var provider = new PbsFrontendCompletionProvider();
        var triggers = provider.triggerCharacters();
        assertEquals(Set.of(".", "@", "/", ":", "-"), triggers);
        assertEquals(
                List.of(".", "@", "/", ":", "-"),
                new PbsFrontendLanguageService().completionTriggerCharacters());
        for (String input : List.of(".", "@", "/", ":", "-", "a", "9", "_", "é", "𐐀"))
            assertTrue(provider.triggersAutomatically(input.codePointAt(0)), input);
        for (String input : List.of(" ", "(", ";", "‿"))
            assertFalse(provider.triggersAutomatically(input.codePointAt(0)), input);
    }

    @Test
    void automaticCompletionOffersModuleReferencesAtImportTriggers() {
        var module = List.of("color", "palette");
        for (var source :
                List.of(
                        "import { Color } from @|core:color;",
                        "import { Color } from @core:|;",
                        "import { Color } from @core:color/|;")) {
            var result = colorImport(source, module, FrontendCompletionTrigger.AUTOMATIC);
            assertTrue(
                    result.items().stream()
                            .anyMatch(item -> item.label().equals("@core:color/palette")),
                    source);
        }
    }

    @Test
    void unknownArityPlacesCaretInsideCall() {
        var candidate =
                new PbsEditorialCompletionCandidate(
                        "compute", PbsEditorialSymbolKind.FUNCTION, "function", "");
        var item = PbsFrontendCompletionProvider.item(candidate, "com", 0, 3, 3);
        assertEquals("compute()", item.tab().text());
        assertEquals(8, item.tab().caretAfterUtf16());
    }

    @Test
    void localFunctionWinsOverHiddenTypeWithSameName() {
        var c = new FrontendEditorialContext(null, null, null);
        var source =
                new FrontendSourceDocument(
                        Path.of("sdk/factory/main.pbs"),
                        "declare struct Helper(pub x: int) {} fn make() -> Helper { return new Helper(1); }",
                        "SDK",
                        "main.pbs",
                        "pbs",
                        true,
                        c,
                        List.of(),
                        "",
                        "sdk",
                        List.of("factory"),
                        FrontendSourceRole.SOURCE);
        var barrel =
                new FrontendSourceDocument(
                        Path.of("sdk/factory/mod.barrel"),
                        "pub fn make() -> Helper;",
                        "SDK",
                        "mod.barrel",
                        "pbs",
                        true,
                        c,
                        List.of(),
                        "",
                        "sdk",
                        List.of("factory"),
                        FrontendSourceRole.MODULE_SURFACE);
        var text = "import { make } from @sdk:factory; fn Helper(x: int) {} fn f() { Hel; }";
        int caret = text.lastIndexOf("Hel;") + 3;
        var doc =
                new FrontendSourceDocument(
                        Path.of("main.pbs"),
                        text,
                        "PROJECT",
                        "main.pbs",
                        "pbs",
                        false,
                        c,
                        List.of(),
                        "",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var result =
                new PbsFrontendCompletionProvider()
                        .complete(
                                new FrontendCompletionRequest(
                                        new FrontendHighlightSnapshot(
                                                doc, List.of(doc, source, barrel), "v1"),
                                        caret,
                                        caret,
                                        FrontendCompletionTrigger.EXPLICIT,
                                        true),
                                () -> false);
        var item =
                result.items().stream()
                        .filter(i -> i.label().equals("Helper"))
                        .findFirst()
                        .orElseThrow();
        assertEquals("Helper()", item.tab().text());
        assertEquals(item.tab().startUtf16() + "Helper(".length(), item.tab().caretAfterUtf16());
    }

    @Test
    void completesModuleReferenceWithoutSemicolon() {
        assertTrue(
                colorImport("import { Color } from @co|").items().stream()
                        .anyMatch(i -> i.label().equals("@core:color")));
    }

    @Test
    void incompleteLiveDocumentKeepsConfirmedSiblingSuggestions() {
        var c = new FrontendEditorialContext(null, null, null);
        var text = "fn f() { Poi";
        var doc =
                new FrontendSourceDocument(
                        Path.of("main.pbs"),
                        text,
                        "PROJECT",
                        "main.pbs",
                        "pbs",
                        false,
                        c,
                        List.of(),
                        "",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var sibling =
                new FrontendSourceDocument(
                        Path.of("helper.pbs"),
                        "declare struct Point();",
                        "PROJECT",
                        "helper.pbs",
                        "pbs",
                        false,
                        c,
                        List.of(),
                        "",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var barrel =
                new FrontendSourceDocument(
                        Path.of("mod.barrel"),
                        "mod struct Point;",
                        "PROJECT",
                        "mod.barrel",
                        "pbs",
                        false,
                        c,
                        List.of(),
                        "",
                        "demo",
                        List.of(),
                        FrontendSourceRole.MODULE_SURFACE);
        var result =
                new PbsFrontendCompletionProvider()
                        .complete(
                                new FrontendCompletionRequest(
                                        new FrontendHighlightSnapshot(
                                                doc, List.of(doc, sibling, barrel), "v1"),
                                        text.length(),
                                        text.length(),
                                        FrontendCompletionTrigger.EXPLICIT,
                                        true),
                                () -> false);
        assertEquals(FrontendCompletionStatus.PARTIAL, result.status());
        assertTrue(result.items().stream().anyMatch(i -> i.label().equals("Point")));
    }

    @Test
    void malformedSiblingDoesNotCreateConfirmedSuggestions() {
        var c = new FrontendEditorialContext(null, null, null);
        var text = "fn f() { hel; }";
        var doc =
                new FrontendSourceDocument(
                        Path.of("main.pbs"),
                        text,
                        "PROJECT",
                        "main.pbs",
                        "pbs",
                        false,
                        c,
                        List.of(),
                        "",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var sibling =
                new FrontendSourceDocument(
                        Path.of("helper.pbs"),
                        "fn helper(",
                        "PROJECT",
                        "helper.pbs",
                        "pbs",
                        false,
                        c,
                        List.of(),
                        "",
                        "demo",
                        List.of(),
                        FrontendSourceRole.SOURCE);
        var barrel =
                new FrontendSourceDocument(
                        Path.of("mod.barrel"),
                        "pub fn helper() -> void;",
                        "PROJECT",
                        "mod.barrel",
                        "pbs",
                        false,
                        c,
                        List.of(),
                        "",
                        "demo",
                        List.of(),
                        FrontendSourceRole.MODULE_SURFACE);
        int caret = text.indexOf("hel;") + 3;
        var result =
                new PbsFrontendCompletionProvider()
                        .complete(
                                new FrontendCompletionRequest(
                                        new FrontendHighlightSnapshot(
                                                doc, List.of(doc, sibling, barrel), "v1"),
                                        caret,
                                        caret,
                                        FrontendCompletionTrigger.EXPLICIT,
                                        true),
                                () -> false);
        assertEquals(FrontendCompletionStatus.PARTIAL, result.status());
        assertFalse(result.items().stream().anyMatch(i -> i.label().equals("helper")));
    }
}
