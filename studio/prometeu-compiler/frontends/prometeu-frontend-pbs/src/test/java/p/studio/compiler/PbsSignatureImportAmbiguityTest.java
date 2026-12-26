package p.studio.compiler;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.compiler.services.*;

class PbsSignatureImportAmbiguityTest {
    private static final String POSITION =
            """
            import { Position as Place } from @demo:geometry;
            """;
    private static final String COORDINATE =
            """
            import { Coordinate as Place } from @demo:coordinates;
            """;
    private static final String SCALE =
            """
            import { scale as adjust } from @demo:geometry;
            """;
    private static final String SHIFT =
            """
            import { shift as adjust } from @demo:coordinates;
            """;

    @Test
    void conflictingImportedAliasesMakeConstructorAnalysisIncomplete() {
        for (var call :
                List.of("new Place<int>(|1)", "new Place<int>.make(|1)", "new Place.make(|1)")) {
            var result = help(POSITION + COORDINATE + "fn run() { " + call + "; }");
            assertTrue(result.available(), call);
            assertFalse(result.complete(), call);
            assertTrue(result.signatures().isEmpty(), call);
            assertTrue(result.callRange().isPresent(), call);
        }
    }

    @Test
    void marksARepeatedImportOfTheSameTypeIncompleteWhenItsBindingIsSuppressed() {
        var result = help(POSITION + POSITION + "fn run() { new Place<int>.make(|1); }");
        assertTrue(result.available());
        assertFalse(result.complete());
        assertTrue(result.signatures().isEmpty());
    }

    @Test
    void preservesSignaturesForAnUnambiguousImportAndAnUnrelatedLocalCall() {
        var imported = help(POSITION + "fn run() { new Place<int>.make(|1); }");
        assertTrue(imported.complete());
        assertEquals(List.of("value: int"), imported.signatures().getFirst().parameterLabels());

        var local =
                help(
                        POSITION
                                + COORDINATE
                                + "declare struct Point(value: int); fn run() { new Point(|1); }");
        assertTrue(local.complete());
        assertEquals(List.of("value: int"), local.signatures().getFirst().parameterLabels());
    }

    @Test
    void aLocalTypeCannotSupplyAConstructorForTheSuppressedAlias() {
        var result =
                help(
                        POSITION
                                + COORDINATE
                                + "declare struct Place(value: int); fn run() { new Place(|1); }");
        assertFalse(result.complete());
        assertTrue(result.signatures().isEmpty());
    }

    @Test
    void conflictingImportedAliasesMakeFunctionAnalysisIncomplete() {
        var result = help(SCALE + SHIFT + "fn run() { adjust(|1); }");
        assertTrue(result.available());
        assertFalse(result.complete());
        assertTrue(result.signatures().isEmpty());
        assertTrue(result.callRange().isPresent());
    }

    @Test
    void identifiesTheFunctionCallWithExplicitTypeArgumentsAndASuppressedAlias() {
        var imports =
                """
                import { wrap_scale as adjust } from @demo:geometry;
                import { wrap_shift as adjust } from @demo:coordinates;
                """;
        var result = help(imports + "fn run() { adjust<int>(|1); }");
        assertTrue(result.available());
        assertFalse(result.complete());
        assertTrue(result.signatures().isEmpty());
        assertTrue(result.callRange().isPresent());
    }

    @Test
    void aRepeatedFunctionImportAndALocalDeclarationCannotSupplyCandidates() {
        var repeated = help(SCALE + SCALE + "fn run() { adjust(|1); }");
        assertFalse(repeated.complete());
        assertTrue(repeated.signatures().isEmpty());

        var conflictingLocal =
                help(SCALE + SHIFT + "fn adjust(local: int) {} fn run() { adjust(|1); }");
        assertFalse(conflictingLocal.complete());
        assertTrue(conflictingLocal.signatures().isEmpty());
    }

    @Test
    void preservesAnUnrelatedFunctionAndALexicalFunctionValue() {
        var imported = help(SCALE + "fn run() { adjust(|1); }");
        assertTrue(imported.complete());
        assertEquals(List.of("value: int"), imported.signatures().getFirst().parameterLabels());

        var unrelated = help(SCALE + SHIFT + "fn local(number: int) {} fn run() { local(|1); }");
        assertTrue(unrelated.complete());
        assertEquals(List.of("number: int"), unrelated.signatures().getFirst().parameterLabels());

        var parameter = help(SCALE + SHIFT + "fn run(adjust: Fn(int) -> int) { adjust(|1); }");
        assertTrue(parameter.complete());
        assertEquals(List.of("int"), parameter.signatures().getFirst().parameterLabels());
    }

    private static FrontendSignatureHelpResult help(String marked) {
        var caller = source("game", "main.pbs", marked.replace("|", ""), FrontendSourceRole.SOURCE);
        var sources = new ArrayList<FrontendSourceDocument>();
        sources.add(caller);
        sources.addAll(module("geometry", "Position", "scale"));
        sources.addAll(module("coordinates", "Coordinate", "shift"));
        var request =
                new FrontendDeclarationSnapshot(
                        new FrontendHighlightSnapshot(caller, sources, "test"),
                        marked.indexOf('|'),
                        true);
        return new PbsFrontendSignatureHelpProvider()
                .resolve(request, FrontendSignatureHelpReason.EXPLICIT, () -> false);
    }

    private static List<FrontendSourceDocument> module(
            String module, String name, String function) {
        var generic = "wrap_" + function + "<T>(value: T) -> T";
        return List.of(
                source(
                        module,
                        "type.pbs",
                        "declare struct "
                                + name
                                + "<T>(value: T) { ctor make(value: T) { this.value = value; } }\n"
                                + "fn "
                                + function
                                + "(value: int) -> int { return value; }\n"
                                + "fn "
                                + generic
                                + " { return value; }",
                        FrontendSourceRole.SOURCE),
                source(
                        module,
                        "mod.barrel",
                        "pub struct "
                                + name
                                + "<T>;\npub fn "
                                + function
                                + "(value: int) -> int;"
                                + "\npub fn "
                                + generic
                                + ";",
                        FrontendSourceRole.MODULE_SURFACE));
    }

    private static FrontendSourceDocument source(
            String module, String name, String text, FrontendSourceRole role) {
        return new FrontendSourceDocument(
                Path.of("src", module, name),
                text,
                "PROJECT",
                name,
                "pbs",
                false,
                new FrontendEditorialContext(null, null, null),
                List.of(),
                "",
                "demo",
                List.of(module),
                role);
    }
}
