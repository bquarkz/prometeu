package p.studio.compiler.backend.irvm;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import p.studio.compiler.pbs.PbsFrontendCompiler;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.parser.PbsBarrelParser;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;

class PbsClosuresTest {
    @Test
    void retiredCallbackDeclarationsAndExportsReject() {
        var source = "declare callback Tick(x: int) -> int; fn probe() -> void {}";
        var diagnostics = DiagnosticSink.empty();
        new PbsFrontendCompiler().compileFile(new FileId(0), source, diagnostics);
        assertTrue(diagnostics.hasErrors());
        var barrelDiagnostics = DiagnosticSink.empty();
        var id = new FileId(0);
        PbsBarrelParser.parse(
                PbsLexer.lex("pub callback Tick;", id, barrelDiagnostics), id, barrelDiagnostics);
        assertTrue(barrelDiagnostics.hasErrors());
    }

    @Test
    void invalidCapturesAndSignaturesReject() {
        for (var body :
                new String[] {
                    "declare callback Old() -> void;",
                    "let x = bind(ctx, handler);",
                    "let n = 1; let f = fn []() -> int { return n; };",
                    "let n = 1; let f = fn [n]() -> void { n = 2; };",
                    "let f = fn [missing]() -> int { return missing; };",
                    "let n = 1; let f = fn [n,n]() -> int { return n; };",
                    "let f: Fn(int) -> bool = fn [](x: int) -> int { return x; };",
                    "let f = fn (x: int) -> int { return x; };",
                    "let f = fn [](x: int) { return x; };",
                    "let f = fn [](x) -> int { return x; };",
                    "let f = fn [](x: int) -> int { x };",
                    "let f = fn [](x: int) -> int { return x; }; let x = f(true);"
                }) {
            var diagnostics = DiagnosticSink.empty();
            new PbsFrontendCompiler()
                    .compileFile(new FileId(0), "fn probe() { " + body + " }", diagnostics);
            assertTrue(diagnostics.hasErrors(), body);
        }
    }
}
