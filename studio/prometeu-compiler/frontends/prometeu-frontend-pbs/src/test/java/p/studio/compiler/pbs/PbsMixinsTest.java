package p.studio.compiler.pbs;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.compiler.pbs.ast.PbsAst.StructDecl;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.tables.ModuleReference;
import p.studio.utilities.structures.ReadOnlyList;

class PbsMixinsTest {
    private static final String LAYERS =
            """
            declare contract Read { fn read() -> int; }
            declare mixin Counter(value: int) {
                private fn helper() -> int { return this.value; }
                fn current() -> int { return this.helper(); }
            }
            declare mixin Tool extends Counter;
            declare struct PulseTool with Tool(value: int) {
                fn helper() -> int { return this.value; }
            }
            """;
    private static final String IMPL =
            "implements Read for Counter using c { fn read()->int { return c.current(); } }";
    private static final String REPLACE =
            "implements Read for PulseTool using p { fn read()->int { return p.helper(); } }";

    private DiagnosticSink compile(String source) {
        var sink = DiagnosticSink.empty();
        new PbsFrontendCompiler().compileFile(new FileId(0), source, sink);
        return sink;
    }

    private void rejects(String source, String code) {
        var diagnostics = compile(source);
        assertTrue(
                diagnostics.stream().anyMatch(d -> d.getCode().equals(code)),
                diagnostics.stream()
                        .map(d -> d.getCode() + " " + d.getMessage())
                        .toList()
                        .toString());
    }

    @Test
    void replacesAnOpenImplementationAndAllowsAnIndependentImplementation() {
        var sink =
                compile(
                        LAYERS
                                + IMPL
                                + " override "
                                + REPLACE
                                + """
                                declare struct Other();
                                implements Read for Other using o { fn read()->int { return 2; } }
                                fn main()->int { let p = new PulseTool(7,3); let r:Read = p; return r.read() + p.current(); }
                                """);
        assertFalse(sink.hasErrors(), sink.stream().map(d -> d.getMessage()).toList().toString());
    }

    @Test
    void diagnosesIllegalOverridesAtTheirDeclarations() {
        rejects(LAYERS + IMPL + REPLACE, "E_SEM_MIXIN_OVERRIDE_REQUIRED");
        rejects(LAYERS + "override " + REPLACE, "E_SEM_MIXIN_OVERRIDE_MISSING");
        rejects(LAYERS + "sealed " + IMPL + " override " + REPLACE, "E_SEM_MIXIN_SEALED");
    }

    @Test
    void baseOnlyResolvesInTheCurrentOverrideAndOnlyAsACall() {
        rejects("fn test() { base.read(); }", "E_SEM_MIXIN_BASE_CONTEXT");
        rejects(
                LAYERS
                        + IMPL
                        + """
                        override implements Read for PulseTool using p {
                            fn read() -> int { return base.other(); }
                        }
                        """,
                "E_SEM_MIXIN_BASE_METHOD");
        for (String use :
                new String[] {
                    "let x = base;",
                    "let x = base.read;",
                    "let x = base as Read;",
                    "base.value = 1;",
                    "base<int>.read();",
                    "let f = fn [base]() -> int { return 1; };"
                }) {
            rejects(
                    LAYERS
                            + IMPL
                            + "override implements Read for PulseTool using p {fn read()->int {"
                            + use
                            + "return 0;}}",
                    "E_SEM_MIXIN_BASE_VALUE");
        }
        rejects(
                LAYERS
                        + """
                        override implements Read for Tool using p {
                            fn read() -> int { return base.read(); }
                        }
                        """,
                "E_SEM_MIXIN_BASE_MISSING");
        rejects(
                LAYERS
                        + "sealed "
                        + IMPL
                        + """
                        override implements Read for Tool using p {
                            fn read() -> int { return base.read(); }
                        }
                        """,
                "E_SEM_MIXIN_SEALED");
    }

    @Test
    void receivedSignaturesStillHaveToMatchTheirContract() {
        rejects(
                """
                declare contract Read { fn read(value: int) -> int; }
                declare mixin Root;
                implements Read for Root using r { fn read(value: bool) -> int { return 1; } }
                declare struct Leaf with Root;
                override implements Read for Leaf using l { fn read(value: int) -> int { return base.read(true); } }
                """,
                "E_SEM_CONTRACT_SIGNATURE");
    }

    @Test
    void baseUsesContractTupleLabelsWhileRetainingTheBodiesOwnBindings() {
        var sink =
                compile(
                        """
                        declare contract Read {
                            fn read(arg: (first: int, second: int)) -> (left: int, right: int);
                        }
                        declare mixin Root;
                        implements Read for Root using r {
                            fn read(arg: (a: int, b: int)) -> (x: int, y: int) {
                                return (x: arg.a, y: arg.b);
                            }
                        }
                        declare struct Leaf with Root;
                        override implements Read for Leaf using l {
                            fn read(arg: (first: int, second: int)) -> (left: int, right: int) {
                                let pair = base.read(arg);
                                return (left: pair.left, right: pair.right);
                            }
                        }
                        """);
        assertFalse(
                sink.hasErrors(),
                sink.stream().map(d -> d.getCode() + " " + d.getMessage()).toList().toString());
    }

    @Test
    void baseIsContextualAndKeepsOrdinaryLexicalBindings() {
        var sink =
                compile(
                        """
                        fn base() -> int { return 4; }
                        declare struct Box(pub n: int) { fn read() -> int { return this.n; } }
                        fn earlier(base: Box) -> int { return base.read(); }
                        fn main() -> int { let value = base(); let base = new Box(value); return earlier(base); }
                        """);
        assertFalse(sink.hasErrors(), sink.stream().map(d -> d.getMessage()).toList().toString());
    }

    @Test
    void baseCanCallAReceivedMethodFromNestedExpressionsAndClosures() {
        var sink = DiagnosticSink.empty();
        var result =
                new PbsFrontendCompiler()
                        .compileFile(
                                new FileId(0),
                                """
                                declare contract Read { fn read() -> int; }
                                declare mixin Root(pub value: int);
                                implements Read for Root using r { fn read() -> int { return r.value; } }
                                declare mixin Child extends Root;
                                override implements Read for Child using c {
                                    fn read() -> int { return base.read() + 1; }
                                }
                                declare struct Leaf<T> with Child(pub data: T);
                                override implements<T> Read for Leaf<T> using leaf {
                                    fn read() -> int {
                                        let choose = fn []() -> Fn() -> int {
                                            return fn []() -> int { return base.read(); };
                                        };
                                        let get = choose();
                                        return get() + base.read();
                                    }
                                }
                                fn main() -> int {
                                    let a: Read = new Leaf<int>(20, 1);
                                    let b: Read = new Leaf<bool>(20, true);
                                    return a.read() + b.read();
                                }
                                """,
                                sink);
        assertFalse(
                sink.hasErrors(),
                sink.stream().map(d -> d.getCode() + " " + d.getMessage()).toList().toString());
        var closures =
                result.executableFunctions().stream()
                        .map(f -> f.callableName())
                        .filter(name -> name.startsWith("$lambda."))
                        .toList();
        assertEquals(4, closures.size());
        assertEquals(
                4,
                closures.stream().distinct().count(),
                "Each copy captures its own concrete receiver type");
    }

    @Test
    void compositionRequiresAMixinAndRejectsCyclesAndPublicCollisions() {
        rejects("declare mixin A extends B; declare mixin B extends A;", "E_SEM_MIXIN_CYCLE");
        rejects("declare struct A(); declare struct B with A;", "E_SEM_MIXIN_BASE");
        rejects(
                "declare mixin A(pub x:int); declare struct B with A(pub x:int);",
                "E_SEM_MIXIN_MEMBER_COLLISION");
    }

    @Test
    void genericConcreteStructUsesOneComposedImplementationForEachApplication() {
        var sink =
                compile(
                        """
                        declare contract Read { fn read()->int; }
                        declare mixin Base(pub n:int);
                        implements Read for Base using b {fn read()->int {return b.n;}}
                        declare struct Pair<T> with Base(pub data:T);
                        fn main()->int {let a=new Pair<int>(3,1); let r:Read=a; return r.read();}
                        """);
        assertFalse(sink.hasErrors(), sink.stream().map(d -> d.getMessage()).toList().toString());
    }

    @Test
    void mixinsAreRejectedInRuntimeTypePositions() {
        rejects(LAYERS + "fn bad(v: Tool) {}", "E_SEM_MIXIN_VALUE");
        rejects(LAYERS + "fn bad() { let x = new Counter(1); }", "E_SEM_MIXIN_VALUE");
        rejects(
                LAYERS + "fn bad() { let p = new PulseTool(1,2); let x = p as Tool; }",
                "E_SEM_MIXIN_VALUE");
    }

    @Test
    void uiBehaviourIsManagedIndependentlyAndCannotBeConstructedByGuest() {
        var sink = DiagnosticSink.empty();
        var coreId = new FileId(40);
        var gameId = new FileId(41);
        var core =
                PbsParser.parse(
                        PbsLexer.lex(
                                "declare mixin Behaviour; declare mixin BehaviourUI;",
                                coreId,
                                sink),
                        coreId,
                        sink);
        var game =
                PbsParser.parse(
                        PbsLexer.lex(
                                """
                                import { BehaviourUI } from @core:scene/ui;
                                declare struct Status with BehaviourUI;
                                fn bad() { let status = new Status(); }
                                """,
                                gameId,
                                sink),
                        gameId,
                        sink);
        var sources =
                List.of(
                        new PbsMixins.Source(
                                core,
                                ReadOnlyList.empty(),
                                new ModuleReference("core", ReadOnlyList.from("scene", "ui")),
                                true,
                                false,
                                true),
                        new PbsMixins.Source(
                                game,
                                ReadOnlyList.empty(),
                                new ModuleReference("app", ReadOnlyList.from("game")),
                                false,
                                false,
                                false));
        var mixins = new PbsMixins(sources, sink);
        var status = (StructDecl) game.topDecls().getFirst();
        assertTrue(mixins.isManagedBehaviourUI(status));
        assertFalse(mixins.isManagedBehaviour(status));
        mixins.prepare();
        assertTrue(
                sink.stream().anyMatch(d -> d.getCode().equals("E_SEM_BEHAVIOUR_CONSTRUCTION")),
                sink.stream().map(d -> d.getCode() + ":" + d.getMessage()).toList().toString());
    }
}
