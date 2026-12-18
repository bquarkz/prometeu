package p.studio.compiler.pbs;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;

class PbsFieldDefaultsTest {
    private DiagnosticSink compile(String source) {
        var diagnostics = DiagnosticSink.empty();
        new PbsFrontendCompiler().compileFile(new FileId(0), source, diagnostics);
        return diagnostics;
    }

    private void accepts(String source) {
        var diagnostics = compile(source);
        assertFalse(
                diagnostics.hasErrors(),
                () ->
                        diagnostics.stream()
                                .map(d -> d.getCode() + " " + d.getMessage())
                                .toList()
                                .toString());
    }

    private void rejects(String source, String code) {
        var diagnostics = compile(source);
        assertTrue(
                diagnostics.stream().anyMatch(d -> d.getCode().equals(code)),
                () ->
                        diagnostics.stream()
                                .map(d -> d.getCode() + " " + d.getMessage())
                                .toList()
                                .toString());
    }

    @Test
    void initializesEveryLayerAndPermitsExplicitConstruction() {
        accepts(
                """
                declare mixin Counter(pub mut count: int = 2);
                declare mixin Enabled extends Counter(pub mut enabled: bool = true);
                declare struct Terminal with Enabled pub mut (id: int = 3, label: optional int = none) {
                    ctor make(id: int) { this.id = id; }
                }
                fn main() {
                    let a = new Terminal();
                    let b = new Terminal(5, false, 6, none);
                    let c = new Terminal.make(7);
                    a.count = 8; a.enabled = false; a.id = 9;
                }
                """);
    }

    @Test
    void requiresDefaultsForEveryFieldOfAZeroArgumentConstruction() {
        rejects(
                "declare struct Required(pub id: int, pub mut on: bool = false); fn main() { let x = new Required(); }",
                "E_SEM_STRUCT_CONSTRUCTION_ARITY");
        rejects(
                "declare struct Required(pub id: int); fn main() { let x = new Required(); }",
                "E_SEM_STRUCT_CONSTRUCTION_ARITY");
        rejects(
                "declare mixin Root(pub x: int); declare struct Child with Root(pub y: int = 0); fn main() { let x = new Child(); }",
                "E_SEM_STRUCT_CONSTRUCTION_ARITY");
        rejects(
                "declare struct Pair(pub a: int = 1, pub b: int = 2); fn main() { let x = new Pair(1); }",
                "E_SEM_STRUCT_CONSTRUCTION_ARITY");
        rejects(
                "declare struct ReadOnly(pub id: int = 1); fn main() { let x = new ReadOnly(); }",
                "E_SEM_STRUCT_CONSTRUCTION_ARITY");
        rejects(
                "declare struct Private(id: int = 1); fn main() { let x = new Private(); }",
                "E_SEM_STRUCT_CONSTRUCTION_ARITY");
        rejects(
                "declare mixin Root(pub x: int = 1); declare struct Child with Root pub mut (y: int = 0); fn main() { let x = new Child(); }",
                "E_SEM_STRUCT_CONSTRUCTION_ARITY");
    }

    @Test
    void checksDefaultsAtTheDeclaration() {
        rejects("declare struct Invalid(pub n: int = true);", "E_SEM_FIELD_DEFAULT_TYPE");
        rejects("declare mixin Unused(pub mut n: int = false);", "E_SEM_FIELD_DEFAULT_TYPE");
        rejects(
                "declare struct Config(); declare mixin Unused(pub mut cfg: Config = true);",
                "E_SEM_FIELD_DEFAULT_TYPE");
        rejects(
                "fn one() -> int { return 1; } declare struct Invalid(pub n: int = one());",
                "E_SEM_FIELD_DEFAULT_CONSTANT");
    }

    @Test
    void permitsNoneForOptionalGenericFields() {
        accepts(
                "declare struct Box<T>(pub mut value: optional T = none); fn main() { let b = new Box<int>(); }");
    }
}
