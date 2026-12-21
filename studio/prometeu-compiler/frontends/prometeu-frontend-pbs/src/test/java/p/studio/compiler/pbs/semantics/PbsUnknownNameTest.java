package p.studio.compiler.pbs.semantics;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.compiler.pbs.PbsFrontendCompiler;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;

class PbsUnknownNameTest {
    @Test
    void reportsUnboundValueAndAcceptsLocalBinding() {
        var invalid = DiagnosticSink.empty();
        new PbsFrontendCompiler()
                .compileFile(new FileId(0), "fn f() -> int { return missing; }", invalid);
        assertTrue(invalid.stream().anyMatch(d -> d.getCode().equals("E_SEM_UNKNOWN_NAME")));
        var valid = DiagnosticSink.empty();
        new PbsFrontendCompiler()
                .compileFile(
                        new FileId(0),
                        "fn f() -> int { let missing: int = 1; return missing; }",
                        valid);
        assertFalse(valid.hasErrors());
    }

    @Test
    void reportsUnboundCallable() {
        var diagnostics = DiagnosticSink.empty();
        new PbsFrontendCompiler().compileFile(new FileId(0), "fn f() { missing(); }", diagnostics);
        assertTrue(diagnostics.stream().anyMatch(d -> d.getCode().equals("E_SEM_UNKNOWN_NAME")));
    }

    @Test
    void acceptsParameterAndLocalReferences() {
        var diagnostics = DiagnosticSink.empty();
        new PbsFrontendCompiler()
                .compileFile(
                        new FileId(0),
                        "fn f(value: int) -> int { let local: int = value; return local; }",
                        diagnostics);
        assertFalse(diagnostics.hasErrors());
    }

    @Test
    void reportsUnboundConstructorArgument() {
        var diagnostics = DiagnosticSink.empty();
        new PbsFrontendCompiler()
                .compileFile(
                        new FileId(0),
                        "declare struct Box(x: int) {} fn f() { let b = new Box(missing); }",
                        diagnostics);
        assertTrue(diagnostics.stream().anyMatch(d -> d.getCode().equals("E_SEM_UNKNOWN_NAME")));
    }

    @Test
    void reportsUnboundNamedConstructorArgument() {
        var diagnostics = DiagnosticSink.empty();
        new PbsFrontendCompiler()
                .compileFile(
                        new FileId(0),
                        "declare struct Ready(pub mut value: int = 0) { ctor make(n: int) { this.value = n; } } fn main() { let x = new Ready.make(missing); }",
                        diagnostics);
        assertTrue(diagnostics.stream().anyMatch(d -> d.getCode().equals("E_SEM_UNKNOWN_NAME")));
    }

    @Test
    void reportsUnknownNamedConstructor() {
        var diagnostics = DiagnosticSink.empty();
        new PbsFrontendCompiler()
                .compileFile(
                        new FileId(0),
                        "declare struct Ready() {} fn main() { let x = new Ready.unknown(); }",
                        diagnostics);
        assertTrue(diagnostics.stream().anyMatch(d -> d.getCode().equals("E_SEM_UNKNOWN_NAME")));
    }

    @Test
    void addressableCannotBeConstructedWithoutDeclarationInIsolatedFile() {
        for (var source :
                List.of(
                        "fn run() -> Addressable { return new Addressable(); }",
                        "fn run() -> void { let value = new Addressable(); }")) {
            var diagnostics = DiagnosticSink.empty();
            new PbsFrontendCompiler().compileFile(new FileId(0), source, diagnostics);
            assertTrue(
                    diagnostics.stream().anyMatch(d -> d.getCode().equals("E_SEM_UNKNOWN_NAME")),
                    diagnostics.stream()
                            .map(d -> d.getCode() + ":" + d.getMessage())
                            .toList()
                            .toString());
        }
    }

    @Test
    void expectedGenericTypeDoesNotAuthorizeAnUnrelatedConstruction() {
        var diagnostics = DiagnosticSink.empty();
        new PbsFrontendCompiler()
                .compileFile(
                        new FileId(0),
                        "declare struct Box<T>(value: T); fn f() -> Box<int> { return new Missing(1); }",
                        diagnostics);
        assertTrue(
                diagnostics.stream().anyMatch(d -> d.getCode().equals("E_SEM_UNRESOLVED_TYPE")),
                diagnostics.stream()
                        .map(d -> d.getCode() + ":" + d.getMessage())
                        .toList()
                        .toString());
    }

    @Test
    void reportsEachUnresolvedTypeOnceAndStillChecksArguments() {
        var diagnostics = DiagnosticSink.empty();
        new PbsFrontendCompiler()
                .compileFile(
                        new FileId(0),
                        "fn f() { let a = new Missing(otherMissing); let b = new Missing(); }",
                        diagnostics);
        assertEquals(
                2,
                diagnostics.stream()
                        .filter(d -> d.getCode().equals("E_SEM_UNRESOLVED_TYPE"))
                        .count());
        assertEquals(
                1,
                diagnostics.stream().filter(d -> d.getCode().equals("E_SEM_UNKNOWN_NAME")).count());
    }

    @Test
    void flowWithoutNominalValidationStillReportsUnknownConstruction() {
        var id = new FileId(3);
        var parseDiagnostics = DiagnosticSink.empty();
        var tokens = PbsLexer.lex("fn f() { let x = new Missing(); }", id, parseDiagnostics);
        var file = PbsParser.parse(tokens, id, parseDiagnostics);
        var diagnostics = DiagnosticSink.empty();
        new PbsFlowSemanticsValidator().validate(file, diagnostics);
        assertEquals(
                1,
                diagnostics.stream().filter(d -> d.getCode().equals("E_SEM_UNKNOWN_NAME")).count());
    }

    @Test
    void rejectedOccurrencesAreScopedToFileAndRealNonemptySpans() {
        var first = PbsRejectedTypeOccurrence.of(new Span(new FileId(1), 5, 12));
        var second = PbsRejectedTypeOccurrence.of(new Span(new FileId(2), 5, 12));
        assertNotEquals(first, second);
        assertNull(PbsRejectedTypeOccurrence.of(Span.none()));
        assertNull(PbsRejectedTypeOccurrence.of(new Span(new FileId(1), 5, 5)));
    }
}
