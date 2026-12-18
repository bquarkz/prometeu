package p.studio.compiler.pbs;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.compiler.models.IRBackendFile;
import p.studio.compiler.models.registry.IRRegistry;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.parser.PbsBarrelParser;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;

class PbsGenericContractsTest {
    private static final String IDENTITY =
            """
            declare contract Identity<T> { fn hash(e: T) -> int; fn equals(a: T, b: T) -> bool; }
            declare service IntIdentity {}
            implements Identity<int> for IntIdentity using strategy {
                fn hash(e: int) -> int { return e; }
                fn equals(a: int, b: int) -> bool { return a == b; }
            }
            """;

    private IRBackendFile compile(String source) {
        var diagnostics = DiagnosticSink.empty();
        var file = new PbsFrontendCompiler().compileFile(new FileId(0), source, diagnostics);
        assertFalse(
                diagnostics.hasErrors(),
                () ->
                        diagnostics.stream()
                                .map(d -> d.getCode() + ": " + d.getMessage())
                                .toList()
                                .toString());
        return file;
    }

    private void rejects(String source, String code) {
        var diagnostics = DiagnosticSink.empty();
        new PbsFrontendCompiler().compileFile(new FileId(0), source, diagnostics);
        assertTrue(
                diagnostics.stream().anyMatch(d -> d.getCode().equals(code)),
                () ->
                        diagnostics.stream()
                                .map(d -> d.getCode() + ": " + d.getMessage())
                                .toList()
                                .toString());
    }

    @Test
    void explicitAndContextualApplicationsProduceConcreteTraits() {
        var file =
                compile(
                        IDENTITY
                                + """
                                fn select(value: Identity<int>) -> Identity<int> { return value; }
                                fn demo() -> bool {
                                    let identity: Identity<int> = IntIdentity;
                                    let explicit = IntIdentity as Identity<int>;
                                    return select(identity).equals(7, explicit.hash(7));
                                }
                                """);
        var traits =
                file.registry().types().stream()
                        .filter(t -> t.body() instanceof IRRegistry.Trait)
                        .toList();
        assertEquals(1, traits.size());
        assertEquals("Identity<int>", traits.getFirst().name());
        assertEquals(1, file.registry().implementations().size());
    }

    @Test
    void sameOwnerHasTwoIndependentApplications() {
        var file =
                compile(
                        """
                        declare contract Echo<T> { fn echo(value: T) -> T; }
                        declare service Strategy {}
                        implements Echo<int> for Strategy using s { fn echo(value: int) -> int { return value; } }
                        implements Echo<bool> for Strategy using s { fn echo(value: bool) -> bool { return value; } }
                        fn demo() -> int {
                            let ints: Echo<int> = Strategy;
                            let flags: Echo<bool> = Strategy;
                            if flags.echo(true) { return ints.echo(42); }
                            return 0;
                        }
                        """);
        assertEquals(2, file.registry().implementations().size());
        assertNotEquals(
                file.registry().implementations().get(0).trait(),
                file.registry().implementations().get(1).trait());
        assertEquals(
                2,
                file.executableFunctions().stream()
                        .filter(f -> f.callableName().contains(".$impl."))
                        .count());
    }

    @Test
    void multipleParametersAndComposedSignaturesAreSubstituted() {
        compile(
                """
                declare contract Convert<A, B> { fn convert(value: A) -> B; }
                declare service Strategy {}
                implements Convert<array<int>, (left: int, right: int)> for Strategy using s {
                    fn convert(value: array<int>) -> (left: int, right: int) { return (left: value[0] else 0, right: 2); }
                }
                fn demo() -> int {
                    let converter: Convert<array<int>, (left: int, right: int)> = Strategy;
                    let pair = converter.convert([40]);
                    return pair.left + pair.right;
                }
                """);
    }

    @Test
    void phantomArgumentsAndSharedArrayStorageRemainNominallyDistinct() {
        var file =
                compile(
                        """
                        declare contract Marker<T> {}
                        declare service Strategy {}
                        implements Marker<array<int>> for Strategy using s {}
                        implements Marker<array<bool>> for Strategy using s {}
                        fn demo() -> int {
                            let a: Marker<array<int>> = Strategy;
                            let b: Marker<array<bool>> = Strategy;
                            return 42;
                        }
                        """);
        assertEquals(
                2,
                file.registry().types().stream()
                        .filter(t -> t.body() instanceof IRRegistry.Trait)
                        .count());
        assertEquals(2, file.registry().implementations().size());
    }

    @Test
    void finiteRecursiveSignatureHasANominalAnchor() {
        var file =
                compile(
                        """
                        declare contract Node<T> { fn next() -> Node<T>; }
                        fn identity(value: Node<int>) -> Node<int> { return value; }
                        """);
        assertEquals(
                1,
                file.registry().types().stream()
                        .filter(t -> t.body() instanceof IRRegistry.Trait)
                        .count());
    }

    @Test
    void expandingRecursiveSignatureIsDiagnosed() {
        rejects(
                """
                declare contract Growing<T> { fn next() -> Growing<array<T>>; }
                fn use(value: Growing<int>) {}
                """,
                "E_SEM_CONTRACT_EXPANSION");
    }

    @Test
    void finiteMutualApplicationsReuseTheirAnchors() {
        var file =
                compile(
                        """
                        declare contract Left<T> { fn next() -> Right<T>; }
                        declare contract Right<T> { fn next() -> Left<T>; }
                        fn identity(value: Left<int>) -> Left<int> { return value; }
                        """);
        assertEquals(
                2,
                file.registry().types().stream()
                        .filter(t -> t.body() instanceof IRRegistry.Trait)
                        .count());
    }

    @Test
    void applicationsRequireExplicitExactArity() {
        rejects(
                "declare contract Identity<T> {} fn use(value: Identity) {}",
                "E_SEM_CONTRACT_ARITY");
        rejects(
                "declare contract Identity<T> {} fn use(value: Identity<int, bool>) {}",
                "E_SEM_CONTRACT_ARITY");
    }

    @Test
    void undeclaredAndDuplicateParametersAreRejected() {
        rejects("declare contract Bad<T> { fn get(value: U); }", "E_SEM_CONTRACT_PARAMETER");
        rejects("declare contract Bad<T, T> {}", "E_SEM_CONTRACT_PARAMETER");
    }

    @Test
    void invalidApplicationsAndImplementationsAreRejected() {
        rejects(
                "declare contract Echo<T> { fn echo(value: T) -> T; } declare service S {} implements Echo<int> for S using s {}",
                "E_SEM_CONTRACT_SIGNATURE");
        rejects(
                IDENTITY
                        + "implements Identity<int> for IntIdentity using s { fn hash(e: int) -> int { return e; } fn equals(a: int, b: int) -> bool { return true; } }",
                "E_SEM_CONTRACT_DUPLICATE_IMPLEMENTATION");
        rejects("declare contract C<T> {} fn use(value: int<bool>) {}", "E_SEM_CONTRACT_ARGUMENT");
    }

    @Test
    void instantiatedContractsAreInvariant() {
        rejects(
                IDENTITY
                        + """
                        fn bad(value: Identity<bool>) { let wrong: Identity<int> = value; }
                        """,
                "E_SEM_CONTRACT_COERCION");
        rejects(
                IDENTITY + "fn bad() { let wrong = IntIdentity as Identity<bool>; }",
                "E_SEM_CONTRACT_COERCION");
    }

    @Test
    void invalidPostSubstitutionArrayElementIsRejected() {
        rejects(
                "declare contract C<T> { fn accept(values: array<T>); } fn bad(value: C<optional int>) {}",
                "E_SEM_ARRAY_ELEMENT_TYPE");
    }

    @Test
    void composedPositionsKeepTheirExistingRestrictions() {
        rejects(
                "declare contract C<T> { fn accept(value: Fn(T) -> int); } fn bad(value: C<void>) {}",
                "E_SEM_FN_PARAMETER");
        rejects(
                "declare contract C<T> { fn get() -> optional T; } fn bad(value: C<void>) {}",
                "E_SEM_INVALID_OPTIONAL_VOID_TYPE_SURFACE");
        rejects("declare contract C<T> {} fn bad(value: C<Self>) {}", "E_SEM_INVALID_SELF_CONTEXT");
    }

    @Test
    void functionReturnNormalizationDoesNotCreateAnotherApplication() {
        compile(
                """
                declare contract Marker<T> {}
                declare service Strategy {}
                implements Marker<Fn() -> int> for Strategy using s {}
                fn demo() { let value: Marker<Fn() -> (value: int)> = Strategy; }
                """);
    }

    @Test
    void barrelPreservesOrderedParameters() {
        var diagnostics = DiagnosticSink.empty();
        var fileId = new FileId(0);
        var barrel =
                PbsBarrelParser.parse(
                        PbsLexer.lex("pub contract Convert<A, B>;", fileId, diagnostics),
                        fileId,
                        diagnostics);
        assertFalse(diagnostics.hasErrors());
        var item = assertInstanceOf(PbsAst.BarrelContractItem.class, barrel.items().getFirst());
        assertEquals(
                List.of("A", "B"),
                item.typeParameters().stream().map(PbsAst.TypeParameter::name).toList());
    }
}
