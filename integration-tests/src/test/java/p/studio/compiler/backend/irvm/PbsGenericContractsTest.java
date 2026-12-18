package p.studio.compiler.backend.irvm;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.compiler.messages.BuilderPipelineConfig;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.messages.HostAdmissionContext;
import p.studio.compiler.models.*;
import p.studio.compiler.models.BuilderPipelineContext;
import p.studio.compiler.pbs.*;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.*;
import p.studio.compiler.source.tables.NameTable;
import p.studio.test.RustBackendPipeline;
import p.studio.test.RustFixtureCompiler;
import p.studio.utilities.logs.LogAggregator;
import p.studio.utilities.structures.ReadOnlyList;

@Tag("integration")
class PbsGenericContractsTest {
    private static final String ECHO =
            "declare contract Echo<T> { fn echo(value: T) -> T; } declare service Strategy {}\n";

    static void compile(String name, String source) throws Exception {
        var diagnostics = DiagnosticSink.empty();
        var id = new FileId(0);
        var ast =
                PbsParser.parse(
                        PbsLexer.lex(source, id, diagnostics),
                        id,
                        diagnostics,
                        PbsParser.ParseMode.ORDINARY);
        var supplemental = ReadOnlyList.<PbsAst.TopDecl>empty();
        var reserved = IRReservedMetadata.empty();
        if (name.equals("native")) {
            var nativeId = new FileId(100);
            var nativeSource =
                    "[BuiltinType(name = \"vec2\", version = 1)] declare builtin type Vector(pub x: float, pub y: float) {}";
            var nativeAst =
                    PbsParser.parse(
                            PbsLexer.lex(nativeSource, nativeId, diagnostics),
                            nativeId,
                            diagnostics,
                            PbsParser.ParseMode.INTERFACE_MODULE);
            supplemental = nativeAst.topDecls();
            reserved =
                    new PbsReservedMetadataExtractor().extract(nativeAst, SourceKind.SDK_INTERFACE);
        }
        var file =
                new PbsFrontendCompiler()
                        .compileParsedFile(
                                id,
                                ast,
                                diagnostics,
                                SourceKind.PROJECT,
                                new ModuleId(0),
                                ReadOnlyList.empty(),
                                HostAdmissionContext.permissiveDefault(),
                                FESurfaceContext.empty(),
                                new NameTable(),
                                supplemental,
                                ReadOnlyList.empty(),
                                ReadOnlyList.empty(),
                                reserved,
                                Map.of());
        assertFalse(
                diagnostics.hasErrors(),
                () ->
                        name
                                + ": "
                                + diagnostics.stream()
                                        .map(d -> d.getCode() + ":" + d.getMessage())
                                        .toList()
                                        .toString());
        var backend =
                IRBackend.builder()
                        .entryPointCallableName("Probe.main")
                        .entryPointModuleId(new ModuleId(0))
                        .executableFunctions(file.executableFunctions())
                        .globals(file.globals())
                        .registry(file.registry())
                        .intrinsicPool(file.intrinsicPool())
                        .callableSignatures(file.callableSignatures())
                        .build();
        var module = RustFixtureCompiler.compile(backend);
        if (name.equals("gc")) module = RustFixtureCompiler.withTestSafepoint(module);
        var directory = Path.of(System.getProperty("pbs.registryConformanceDirectory"));
        Files.createDirectories(directory);
        Files.writeString(
                directory.resolve("pbs-generic-contract-" + name + ".ir.txt"),
                file.executableFunctions().stream()
                        .map(f ->
                                f.callableName()
                                        + " "
                                        + f.metadata()
                                        + "\n"
                                        + f.instructions().stream()
                                                .map(Object::toString)
                                                .collect(Collectors.joining("\n")))
                        .collect(Collectors.joining("\n\n")));
        Files.write(directory.resolve("pbs-generic-contract-" + name + ".pbx"), module);
    }

    @Test
    void concreteAndGenericContractsHaveTheSameBehavior() throws Exception {
        for (var generic : new boolean[] {true, false}) {
            var declaration =
                    generic
                            ? "declare contract Identity<T> { fn hash(e: T) -> int; fn equals(a: T, b: T) -> bool; }"
                            : "declare contract IntContract { fn hash(e: int) -> int; fn equals(a: int, b: int) -> bool; }";
            var application = generic ? "Identity<int>" : "IntContract";
            compile(
                    generic ? "identity" : "manual",
                    declaration
                            + "declare service Strategy {} implements "
                            + application
                            + " for Strategy using s {"
                            + "fn hash(e: int) -> int { return e; } fn equals(a: int, b: int) -> bool { return a == b; } } "
                            + "declare service Probe { fn main() -> int { let identity: "
                            + application
                            + " = Strategy; if identity.equals(7, 7) { return identity.hash(42); } return 0; } }");
        }
    }

    @Test
    void oneOwnerDispatchesIndependentApplicationsAndExplicitViews() throws Exception {
        compile(
                "multiple",
                ECHO
                        + """
                        implements Echo<int> for Strategy using s { fn echo(value: int) -> int { return value; } }
                        implements Echo<bool> for Strategy using s { fn echo(value: bool) -> bool { return value; } }
                        declare service Probe { fn main() -> int {
                            let ints: Echo<int> = Strategy;
                            let flags = ints as Echo<bool>;
                            if flags.echo(true) { return ints.echo(42); }
                            return 0;
                        } }
                        """);
    }

    @Test
    void composedArgumentsPreserveCompleteGroups() throws Exception {
        compile(
                "tuple",
                """
                declare contract Convert<A, B> { fn convert(value: A) -> B; }
                declare service Strategy {}
                implements Convert<array<int>, (left: int, right: int)> for Strategy using s {
                    fn convert(value: array<int>) -> (left: int, right: int) { return (left: value[0] else 0, right: 2); }
                }
                declare service Probe { fn main() -> int {
                    let c: Convert<array<int>, (left: int, right: int)> = Strategy;
                    let pair = c.convert([40]); return pair.left + pair.right;
                } }
                """);
        compile(
                "optional",
                ECHO
                        + """
                        implements Echo<optional int> for Strategy using s { fn echo(value: optional int) -> optional int { return value; } }
                        declare service Probe { fn main() -> int {
                            let c: Echo<optional int> = Strategy;
                            if let wrong = c.echo(none) { return 0; }
                            return c.echo(some(42)) else 0;
                        } }
                        """);
        compile(
                "function",
                ECHO
                        + """
                        implements Echo<Fn(int) -> int> for Strategy using s { fn echo(value: Fn(int) -> int) -> Fn(int) -> int { return value; } }
                        fn add(value: int) -> int { return value + 2; }
                        declare service Probe { fn main() -> int {
                            let c: Echo<Fn(int) -> int> = Strategy;
                            let f = c.echo(add); return f(40);
                        } }
                        """);
        compile(
                "contract",
                ECHO
                        + """
                        declare contract Read<T> { fn read() -> T; }
                        implements Read<int> for Strategy using s { fn read() -> int { return 42; } }
                        implements Echo<Read<int>> for Strategy using s { fn echo(value: Read<int>) -> Read<int> { return value; } }
                        declare service Probe { fn main() -> int {
                            let reader: Read<int> = Strategy;
                            let c: Echo<Read<int>> = Strategy;
                            return c.echo(reader).read();
                        } }
                        """);
        compile(
                "native",
                ECHO
                        + """
                        implements Echo<Vector> for Strategy using s { fn echo(value: Vector) -> Vector { return value; } }
                        declare service Probe { fn main() -> int {
                            let c: Echo<Vector> = Strategy;
                            let value = c.echo(new Vector(20.0, 22.0));
                            return (value.x + value.y) as int;
                        } }
                        """);
    }

    @Test
    void finiteRecursionPhantomArgumentsAndReceiverIdentityExecute() throws Exception {
        compile(
                "recursive",
                """
                declare contract Node<T> { fn next() -> Node<T>; fn value() -> T; }
                declare service Strategy {}
                implements Node<int> for Strategy using s {
                    fn next() -> Node<int> { return Strategy; }
                    fn value() -> int { return 42; }
                }
                declare service Probe { fn main() -> int { let node: Node<int> = Strategy; return node.next().value(); } }
                """);
        compile(
                "phantom",
                """
                declare contract Marker<T> { fn answer() -> int; }
                declare service Strategy {}
                implements Marker<array<int>> for Strategy using s { fn answer() -> int { return 42; } }
                implements Marker<array<bool>> for Strategy using s { fn answer() -> int { return 42; } }
                declare service Probe { fn main() -> int {
                    let first: Marker<array<int>> = Strategy;
                    let second: Marker<array<bool>> = Strategy;
                    return first.answer() + second.answer() - 42;
                } }
                """);
        compile(
                "receiver",
                """
                declare contract Read<T> { fn read() -> T; }
                declare struct Counter(pub mut value: int) { fn increment() { this.value += 1; } }
                implements Read<int> for Counter using counter { fn read() -> int { return counter.value; } }
                declare service Probe { fn main() -> int {
                    let counter = new Counter(41);
                    let reader: Read<int> = counter;
                    counter.increment(); return reader.read();
                } }
                """);
    }

    @Test
    void contractCaptureSurvivesARealGcSafepoint() throws Exception {
        compile(
                "gc",
                """
                declare contract Read<T> { fn read() -> T; }
                declare struct Counter(pub value: int);
                implements Read<int> for Counter using counter { fn read() -> int { return counter.value; } }
                fn capture() -> Fn() -> int {
                    let reader: Read<int> = new Counter(42);
                    return fn [reader]() -> int { return reader.read(); };
                }
                declare service Probe {
                    fn garbage() { let discarded: array<int> = new array(1); }
                    fn collect() { let marker = 314159; }
                    fn main() -> int {
                        let read = capture();
                        for i: int from 0 until 1100 { Probe.garbage(); }
                        Probe.collect(); return read();
                    }
                }
                """);
    }

    @Test
    void installedContractExampleExecutes() throws Exception {
        try (var stream =
                PbsFrontendCompiler.class.getResourceAsStream(
                        "/pbs-knowledge/examples/game/1/src/contracts.pbs")) {
            assertNotNull(stream);
            compile(
                    "installed",
                    new String(stream.readAllBytes(), StandardCharsets.UTF_8)
                            + "\ndeclare service Probe { fn main() -> int { return contractExample(); } }");
        }
    }

    @Test
    void moduleOriginsAliasesAndExportedStrategiesExecute(@TempDir Path root) throws Exception {
        Files.createDirectories(root.resolve("src/policy"));
        Files.createDirectories(root.resolve("src/facade"));
        Files.createDirectories(root.resolve("src/left"));
        Files.createDirectories(root.resolve("src/right"));
        Files.writeString(
                root.resolve("prometeu.json"),
                """
                {"name":"app","version":"1.0.0","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[]}
                """);
        Files.writeString(root.resolve("src/mod.barrel"), "pub fn frame() -> void;");
        for (var name : new String[] {"left", "right"}) {
            Files.writeString(root.resolve("src/" + name + "/mod.barrel"), "pub struct Enemy;");
            Files.writeString(
                    root.resolve("src/" + name + "/main.pbs"),
                    "declare struct Enemy(pub hp: int);");
        }
        Files.writeString(
                root.resolve("src/policy/mod.barrel"),
                "pub contract Identity<T>; pub contract Marker<T>; pub service Strategy;");
        Files.writeString(
                root.resolve("src/facade/mod.barrel"),
                "pub contract Identity<T>; pub contract Marker<T>;");
        Files.writeString(
                root.resolve("src/facade/main.pbs"),
                "import { Identity, Marker } from @app:policy;");
        Files.writeString(
                root.resolve("src/policy/main.pbs"),
                """
                import { Enemy as A } from @app:left;
                import { Enemy as B } from @app:right;
                declare contract Identity<T> { fn hash(value: T) -> int; }
                declare contract Marker<T> { fn tag() -> int; }
                declare service Strategy {}
                implements Identity<int> for Strategy using s { fn hash(value: int) -> int { return value; } }
                implements Marker<A> for Strategy using s { fn tag() -> int { return 20; } }
                implements Marker<B> for Strategy using s { fn tag() -> int { return 22; } }
                """);
        Files.writeString(
                root.resolve("src/main.pbs"),
                """
                import { Identity as Policy, Marker as Tag } from @app:facade;
                import { Strategy as Selected } from @app:policy;
                import { Enemy as Left } from @app:left;
                import { Enemy as Right } from @app:right;
                [Frame]
                fn frame() -> void {
                    let identity: Policy<int> = Selected;
                    let left: Tag<Left> = Selected;
                    let right: Tag<Right> = Selected;
                    if identity.hash(42) != 42 { let fail = 1 / 0; }
                    if left.tag() + right.tag() != 42 { let fail = 1 / 0; }
                }
                """);
        var result =
                RustBackendPipeline.create()
                        .compile(
                                BuilderPipelineContext.fromConfig(
                                        new BuilderPipelineConfig(false, root.toString())),
                                LogAggregator.stdout());
        assertFalse(
                result.diagnostics().stream().anyMatch(d -> d.isError()),
                result.diagnostics().toString());
        assertTrue(result.bytecodeBytes().length > 0);
        Files.write(
                Path.of(
                        System.getProperty("pbs.registryConformanceDirectory"),
                        "pbs-generic-contract-imports.pbx"),
                result.bytecodeBytes());
    }
}
