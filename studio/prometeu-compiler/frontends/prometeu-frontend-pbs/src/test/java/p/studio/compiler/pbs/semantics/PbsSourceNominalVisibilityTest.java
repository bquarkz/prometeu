package p.studio.compiler.pbs.semantics;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

class PbsSourceNominalVisibilityTest {
    private PbsAst.File parse(String text, FileId id) {
        var diagnostics = DiagnosticSink.empty();
        var file = PbsParser.parse(PbsLexer.lex(text, id, diagnostics), id, diagnostics);
        assertFalse(diagnostics.hasErrors());
        return file;
    }

    @Test
    void unresolvedTypeAndConstructorRequireAVisibleBinding() {
        var file = parse("fn f(x: Vec2) -> Vec2 { return new Vec2(1.0, 2.0); }", new FileId(1));
        var diagnostics = DiagnosticSink.empty();
        PbsSourceNominalVisibility.validate(file, ReadOnlyList.empty(), diagnostics, () -> {});
        assertEquals(
                3,
                diagnostics.stream()
                        .filter(d -> d.getCode().equals("E_SEM_UNRESOLVED_TYPE"))
                        .count());
        var constructor =
                diagnostics.stream().filter(d -> d.getSpan().getStart() == 35).findFirst();
        assertTrue(constructor.isPresent());
        assertEquals(4, constructor.orElseThrow().getSpan().length());
    }

    @Test
    void importedAliasAndOwnGenericsAreVisible() {
        var file =
                parse(
                        "import { Vec2 as V } from @core:math; fn f<T>(x: V, y: T) -> V { return x; }",
                        new FileId(1));
        var provider = parse("declare struct Vec2(x: float) {}", new FileId(2));
        var binding =
                new PbsAst.TypeBindingDecl(
                        "V",
                        provider.topDecls().getFirst(),
                        file.imports().getFirst().items().getFirst().span());
        var diagnostics = DiagnosticSink.empty();
        PbsSourceNominalVisibility.validate(
                file, ReadOnlyList.wrap(List.of(binding)), diagnostics, () -> {});
        assertFalse(diagnostics.hasErrors());
    }

    @Test
    void methodGenericDoesNotLeakIntoNeighboringMethod() {
        var file =
                parse(
                        "declare struct Box() { fn first<T>(x: T) {} fn second(x: T) {} }",
                        new FileId(1));
        var diagnostics = DiagnosticSink.empty();
        PbsSourceNominalVisibility.validate(file, ReadOnlyList.empty(), diagnostics, () -> {});
        assertEquals(
                1,
                diagnostics.stream()
                        .filter(d -> d.getCode().equals("E_SEM_UNRESOLVED_TYPE"))
                        .count());
    }

    @Test
    void addressableIsIntrinsicOnlyAsNonGenericType() {
        var good =
                parse(
                        "fn f(x: optional Addressable) -> Addressable { return x else x; }",
                        new FileId(1));
        var valid = DiagnosticSink.empty();
        PbsSourceNominalVisibility.validate(good, ReadOnlyList.empty(), valid, () -> {});
        assertFalse(valid.hasErrors());
        var bad = parse("fn f(x: Addressable<int>) {}", new FileId(2));
        var invalid = DiagnosticSink.empty();
        PbsSourceNominalVisibility.validate(bad, ReadOnlyList.empty(), invalid, () -> {});
        assertTrue(invalid.stream().anyMatch(d -> d.getCode().equals("E_SEM_UNRESOLVED_TYPE")));
    }

    @Test
    void unitIsNotAnImplicitType() {
        var file = parse("fn f(x: unit) {}", new FileId(1));
        var diagnostics = DiagnosticSink.empty();
        PbsSourceNominalVisibility.validate(file, ReadOnlyList.empty(), diagnostics, () -> {});
        assertTrue(diagnostics.stream().anyMatch(d -> d.getCode().equals("E_SEM_UNRESOLVED_TYPE")));
    }

    @Test
    void genericConstructorReportsOnlyTheUnboundName() {
        var text = "fn f() { let x = new Hidden<int>(); }";
        var file = parse(text, new FileId(1));
        var diagnostics = DiagnosticSink.empty();
        PbsSourceNominalVisibility.validate(file, ReadOnlyList.empty(), diagnostics, () -> {});
        var diagnostic =
                diagnostics.stream()
                        .filter(d -> d.getCode().equals("E_SEM_UNRESOLVED_TYPE"))
                        .findFirst()
                        .orElseThrow();
        assertEquals(text.indexOf("Hidden"), diagnostic.getSpan().getStart());
        assertEquals("Hidden".length(), diagnostic.getSpan().length());
    }
}
