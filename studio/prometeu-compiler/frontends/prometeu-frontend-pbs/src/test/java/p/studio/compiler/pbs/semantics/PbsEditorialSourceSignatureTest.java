package p.studio.compiler.pbs.semantics;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

class PbsEditorialSourceSignatureTest {
    private final PbsEditorialSupportService service = new PbsEditorialSupportService();

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "int | result<Io> int",
                "int | result<Io>",
                "int | result<Io> (left: int, right: float)",
                "optional int | optional int",
                "array<optional int> | void",
                "Fn(optional int, array<int>) -> optional int | Fn(int) -> (left: int, right: float)",
                "(Fn(int) -> optional int) | (Fn(int) -> optional int)",
                "optional (Fn(int) -> int) | optional (Fn(int) -> int)",
                "(left: int, right: array<optional float>) | (left: int, right: float)"
            })
    void signaturesRoundTripWithTheSameTypesAcrossFourSurfaces(String input, String output) {
        String declarations = "declare error Io { Failed; } ";
        String source =
                declarations
                        + "fn choose(input: "
                        + input
                        + ") -> "
                        + output
                        + " {} "
                        + "fn caller(input: "
                        + input
                        + ") { choose(input); }";
        var ast = parse(source);
        int call = source.lastIndexOf("choose(input)");
        var signature =
                service.signatureHelp(source, ast, ReadOnlyList.empty(), call + 7)
                        .orElseThrow()
                        .signatures()
                        .getFirst();
        assertEquals("choose(input: " + input + ") -> " + output, signature.label());
        assertEquals(List.of("input: " + input), signature.parameterLabels());
        assertEquals(output, signature.returnLabel());
        assertEquals(
                signature.label(),
                service.hover(source, ast, ReadOnlyList.empty(), call + 1)
                        .orElseThrow()
                        .signatures()
                        .getFirst()
                        .label());
        assertEquals(
                signature.label(),
                service.completion(source, ast, ReadOnlyList.empty(), call + 2).stream()
                        .filter(c -> c.label().equals("choose"))
                        .findFirst()
                        .orElseThrow()
                        .detail());
        assertEquals(
                signature.label().substring("choose".length()),
                service.documentSymbols(ast).get(1).detail());

        var original = (PbsAst.FunctionDecl) ast.topDecls().get(1);
        var reparsed =
                (PbsAst.FunctionDecl)
                        parse(declarations + "fn " + signature.label() + " {}").topDecls().get(1);
        assertEquals(original.returnKind(), reparsed.returnKind());
        sameType(original.resultErrorType(), reparsed.resultErrorType());
        sameType(original.returnType(), reparsed.returnType());
        sameType(
                original.parameters().getFirst().typeRef(),
                reparsed.parameters().getFirst().typeRef());
        if (output.startsWith("result")) {
            // A syntactically valid label must still point at the same nominal error declaration.
            var originalError =
                    service.definition(
                            source, ast, ReadOnlyList.empty(), source.indexOf("result<Io>") + 7);
            assertEquals(ast.topDecls().getFirst().span(), originalError.getFirst().span());
        }
    }

    @Test
    void semanticHintsShareTheSourceProjectionAndDoNotHideUnknownPayloads() {
        var formatter = new PbsSourceTypeFormatter();
        var error = PbsFlowSemanticSupport.TypeView.error("Io");
        var integer = PbsFlowSemanticSupport.TypeView.intType();
        assertEquals(
                "result<Io>",
                formatter.format(
                        PbsFlowSemanticSupport.TypeView.result(
                                error, PbsFlowSemanticSupport.TypeView.unit())));
        assertEquals(
                "result<Io> (left: int, right: float)",
                formatter.format(
                        PbsFlowSemanticSupport.TypeView.result(
                                error,
                                PbsFlowSemanticSupport.TypeView.tuple(
                                        List.of(
                                                new PbsFlowSemanticSupport.TupleField(
                                                        "left", integer),
                                                new PbsFlowSemanticSupport.TupleField(
                                                        "right",
                                                        PbsFlowSemanticSupport.TypeView
                                                                .floatType()))))));
        assertEquals(
                "Fn(optional int) -> array<int>",
                formatter.format(
                        PbsFlowSemanticSupport.TypeView.function(
                                "Fn",
                                List.of(PbsFlowSemanticSupport.TypeView.optional(integer)),
                                PbsFlowSemanticSupport.TypeView.array(integer))));
        assertNull(
                formatter.format(
                        PbsFlowSemanticSupport.TypeView.result(
                                error, PbsFlowSemanticSupport.TypeView.unknown())));
        assertNull(
                formatter.format(
                        PbsFlowSemanticSupport.TypeView.function(
                                "Fn",
                                List.of(PbsFlowSemanticSupport.TypeView.unknown()),
                                integer)));
        assertEquals("?", formatter.format(PbsAst.TypeRef.error(Span.none())));
    }

    @Test
    void incompleteCallKeepsKnownSignatureWithoutInventingAType() {
        String source =
                "fn choose(input: optional Missing) -> optional Missing {} fn caller() { choose(";
        var id = new FileId(0);
        var diagnostics = DiagnosticSink.empty();
        var ast = PbsParser.parse(PbsLexer.lex(source, id, diagnostics), id, diagnostics);
        assertTrue(diagnostics.hasErrors());
        var signature =
                service.signatureHelp(source, ast, ReadOnlyList.empty(), source.length())
                        .orElseThrow()
                        .signatures()
                        .getFirst();
        assertEquals("choose(input: optional Missing) -> optional Missing", signature.label());
    }

    private static PbsAst.File parse(String source) {
        var id = new FileId(0);
        var diagnostics = DiagnosticSink.empty();
        var ast = PbsParser.parse(PbsLexer.lex(source, id, diagnostics), id, diagnostics);
        assertFalse(diagnostics.hasErrors(), () -> diagnostics.stream().toList().toString());
        return ast;
    }

    private static void sameType(PbsAst.TypeRef expected, PbsAst.TypeRef actual) {
        if (expected == null) {
            assertNull(actual);
            return;
        }
        assertNotNull(actual);
        assertEquals(expected.kind(), actual.kind());
        assertEquals(expected.name(), actual.name());
        sameType(expected.inner(), actual.inner());
        assertEquals(expected.arguments().size(), actual.arguments().size());
        for (int i = 0; i < expected.arguments().size(); i++)
            sameType(expected.arguments().get(i), actual.arguments().get(i));
        assertEquals(expected.fields().size(), actual.fields().size());
        for (int i = 0; i < expected.fields().size(); i++) {
            assertEquals(expected.fields().get(i).label(), actual.fields().get(i).label());
            sameType(expected.fields().get(i).typeRef(), actual.fields().get(i).typeRef());
        }
    }
}
