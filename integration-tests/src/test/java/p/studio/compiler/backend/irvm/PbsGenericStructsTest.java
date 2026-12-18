package p.studio.compiler.backend.irvm;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.compiler.messages.BuilderPipelineConfig;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.messages.HostAdmissionContext;
import p.studio.compiler.models.*;
import p.studio.compiler.models.BuilderPipelineContext;
import p.studio.compiler.pbs.*;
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
class PbsGenericStructsTest {
    private static final String BOX =
            """
            declare struct Box<T>(value: T) {
                fn get() -> T { return this.value; }
                fn set(value: T) { this.value = value; }
            }
            """;

    private static Path directory() {
        return Path.of(System.getProperty("pbs.registryConformanceDirectory"));
    }

    private static void compile(String name, String source) throws Exception {
        var diagnostics = DiagnosticSink.empty();
        var id = new FileId(0);
        var ast =
                PbsParser.parse(
                        PbsLexer.lex(source, id, diagnostics),
                        id,
                        diagnostics,
                        PbsParser.ParseMode.ORDINARY);
        if (PbsMixins.needed(ast)) {
            var sourceUnit =
                    new PbsMixins.Source(ast, ReadOnlyList.empty(), id, false, false, false);
            ast = new PbsMixins(List.of(sourceUnit), diagnostics).prepare().get(id);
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
                                new NameTable());
        assertFalse(
                diagnostics.hasErrors(),
                () ->
                        name
                                + ": "
                                + diagnostics.stream()
                                        .map(d -> d.getCode() + ":" + d.getMessage())
                                        .toList());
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
        Files.createDirectories(directory());
        Files.write(directory().resolve("pbs-generic-struct-" + name + ".pbx"), module);
    }

    @Test
    void composedDefaultsAndExplicitConstructorsExecute() throws Exception {
        compile(
                "defaults",
                """
                declare mixin Counter(pub mut count: int = 2);
                declare mixin Toggle extends Counter(pub mut on: bool = true);
                declare struct Terminal<T> with Toggle pub mut (id: int = 3, peer: optional int = none) {
                    ctor make(id: int) { this.id = id; }
                }
                declare mixin PrivateState(hidden: int = -3) {
                    fn hiddenValue() -> int { return this.hidden; }
                }
                declare struct Reserved with PrivateState(pub mut value: int = 1) {
                    ctor make(value: int) { this.value = value; }
                }
                declare service Probe { fn main() -> int {
                    let a = new Terminal<int>();
                    if a.count != 2 or !a.on or a.id != 3 { return 1; }
                    if (a.peer else 17) != 17 { return 2; }
                    a.count = 8; a.id = 9; a.on = false;
                    let b = new Terminal<int>(4, false, 5, none);
                    let c = new Terminal<int>.make(6);
                    let d = new Reserved.make(9);
                    if b.count != 4 or b.on or b.id != 5 { return 3; }
                    if c.count != 2 or !c.on or c.id != 6 { return 4; }
                    if d.hiddenValue() != -3 or d.value != 9 { return 5; }
                    return a.count + a.id + b.count + b.id + c.count + c.id + 8;
                } }
                """);
    }

    @Test
    void genericAndHandwrittenObjectsPreserveReferenceIdentity() throws Exception {
        compile(
                "basic",
                BOX
                        + """
                        declare service Probe { fn main() -> int {
                            let box = new Box<int>(40); let alias = box;
                            alias.set(42); return box.get();
                        } }
                        """);
        compile(
                "manual",
                """
                declare struct IntBox(value: int) {
                    fn get() -> int { return this.value; }
                    fn set(value: int) { this.value = value; }
                }
                declare service Probe { fn main() -> int {
                    let box = new IntBox(40); let alias = box;
                    alias.set(42); return box.get();
                } }
                """);
    }

    @Test
    void constructorsSelfAndPhantomApplicationsAreConcrete() throws Exception {
        compile(
                "constructor",
                """
                declare struct Box<T>(value: T) {
                    ctor make(value: T) { this.value = value; }
                    fn same() -> Self { return this; }
                    fn get() -> T { return this.value; }
                }
                declare service Probe { fn main() -> int {
                    let box = new Box<int>.make(42); return box.same().get();
                } }
                """);
        compile(
                "phantom",
                """
                declare struct Marker<T>() { fn answer() -> int { return 21; } }
                declare service Probe { fn main() -> int {
                    let a = new Marker<int>(); let b = new Marker<long>(); return a.answer() + b.answer();
                } }
                """);
    }

    @Test
    void composedStorageAndCompleteGroupsExecute() throws Exception {
        compile(
                "multiple",
                """
                declare struct Pair<K, V>(key: K, value: V) {
                    fn first() -> K { return this.key; }
                    fn second() -> V { return this.value; }
                }
                declare service Probe { fn main() -> int {
                    let pair = new Pair<int, int>(20, 22); return pair.first() + pair.second();
                } }
                """);
        compile(
                "tuple",
                BOX
                        + """
                        declare service Probe { fn main() -> int {
                            let box = new Box<(left: int, right: int)>((left: 20, right: 22));
                            let pair = box.get(); return pair.left + pair.right;
                        } }
                        """);
        compile(
                "optional",
                BOX
                        + """
                        declare service Probe { fn main() -> int {
                            let box = new Box<optional int>(none); box.set(some(42)); return box.get() else 0;
                        } }
                        """);
        compile(
                "array",
                BOX
                        + """
                        declare service Probe { fn main() -> int {
                            let box = new Box<array<int>>([42]); return box.get()[0] else 0;
                        } }
                        """);
        compile(
                "recursive",
                """
                declare struct Node<T>(value: T, next: optional Node<T>) { fn get() -> T { return this.value; } }
                declare service Probe { fn main() -> int { let node = new Node<int>(42, none); return node.get(); } }
                """);
    }

    @Test
    void freeFunctionsFnAndOwnerBoundDispatchInteract() throws Exception {
        compile(
                "combined",
                BOX
                        + """
                        declare contract Reader<T> { fn read() -> T; }
                        implements<T> Reader<T> for Box<T> using box { fn read() -> T { return box.get(); } }
                        fn read<T>(reader: Reader<T>) -> T { return reader.read(); }
                        declare service Probe { fn main() -> int {
                            let box = new Box<int>(42); let reader: Reader<int> = box;
                            let invoke: Fn(Reader<int>) -> int = read<int>; return invoke(reader);
                        } }
                        """);
        compile(
                "function",
                """
                fn identity<T>(value: T) -> T { return value; }
                declare service Probe { fn main() -> int { let f: Fn(int) -> int = identity<int>; return f(42); } }
                """);
        compile(
                "function-manual",
                """
                fn identity(value: int) -> int { return value; }
                declare service Probe { fn main() -> int { let f: Fn(int) -> int = identity; return f(42); } }
                """);
    }

    @Test
    void specializedCapturesRemainRootedAcrossCollection() throws Exception {
        compile(
                "gc",
                BOX
                        + """
                        fn capture<T>(value: T) -> Fn() -> T {
                            let box = new Box<T>(value); return fn [box]() -> T { return box.get(); };
                        }
                        declare service Probe {
                            fn garbage() { let discarded: array<int> = new array(1); }
                            fn collect() { let marker = 314159; }
                            fn main() -> int {
                                let read = capture<int>(42);
                                for i: int from 0 until 1100 { Probe.garbage(); }
                                Probe.collect(); return read();
                            }
                        }
                        """);
    }

    @Test
    void installedGenericExampleUsesTheSameProductionPipeline() throws Exception {
        try (var stream =
                PbsFrontendCompiler.class.getResourceAsStream(
                        "/pbs-knowledge/examples/game/1/src/generics.pbs")) {
            assertNotNull(stream);
            compile(
                    "installed",
                    new String(stream.readAllBytes(), StandardCharsets.UTF_8)
                            + "\ndeclare service Probe { fn main() -> int { return genericsExample(); } }");
        }
    }

    @Test
    void importsAliasesReexportsAndDefinitionScopedHelpersExecute(@TempDir Path root)
            throws Exception {
        Files.createDirectories(root.resolve("src/policy"));
        Files.createDirectories(root.resolve("src/facade"));
        Files.writeString(
                root.resolve("prometeu.json"),
                """
                {"name":"app","version":"1.0.0","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[]}
                """);
        Files.writeString(root.resolve("src/mod.barrel"), "pub fn frame() -> void;");
        var exports =
                "pub struct Box<T>; pub contract Reader<T>; pub fn read<T>(reader: Reader<T>) -> T; pub fn wrap<U>(value: U) -> Box<U>;";
        Files.writeString(root.resolve("src/policy/mod.barrel"), exports);
        Files.writeString(root.resolve("src/facade/mod.barrel"), exports);
        Files.writeString(
                root.resolve("src/facade/main.pbs"),
                "import { Box, Reader, read, wrap } from @app:policy;");
        Files.writeString(
                root.resolve("src/policy/main.pbs"),
                BOX
                        + """
                        declare contract Reader<T> { fn read() -> T; }
                        implements<T> Reader<T> for Box<T> using box { fn read() -> T { return box.get(); } }
                        fn helper<T>(value: T) -> T { return value; }
                        fn wrap<U>(value: U) -> Box<U> { return new Box<U>(helper<U>(value)); }
                        fn read<T>(reader: Reader<T>) -> T { return reader.read(); }
                        """);
        Files.writeString(
                root.resolve("src/main.pbs"),
                """
                import { Box as B, Reader as R, read as invoke, wrap as make } from @app:facade;
                fn helper(value: int) -> int { return 0; }
                [Frame] fn frame() -> void {
                    let box: B<int> = make<int>(42); let reader: R<int> = box;
                    let f: Fn(R<int>) -> int = invoke<int>;
                    if f(reader) != 42 { let fail = 1 / 0; }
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
        Files.createDirectories(directory());
        Files.write(directory().resolve("pbs-generic-struct-imports.pbx"), result.bytecodeBytes());
    }

    @Test
    void homonymousArgumentsFromDifferentModulesRemainNominallyDistinct(@TempDir Path root)
            throws Exception {
        for (var module : new String[] {"policy", "left", "right"})
            Files.createDirectories(root.resolve("src/" + module));
        Files.writeString(
                root.resolve("prometeu.json"),
                """
                {"name":"app","version":"1.0.0","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[]}
                """);
        Files.writeString(root.resolve("src/mod.barrel"), "pub fn frame() -> void;");
        Files.writeString(root.resolve("src/policy/mod.barrel"), "pub struct Box<T>;");
        Files.writeString(root.resolve("src/policy/main.pbs"), BOX);
        for (var module : new String[] {"left", "right"}) {
            Files.writeString(root.resolve("src/" + module + "/mod.barrel"), "pub struct Enemy;");
            Files.writeString(
                    root.resolve("src/" + module + "/main.pbs"),
                    "declare struct Enemy(pub hp: int);");
        }
        Files.writeString(
                root.resolve("src/main.pbs"),
                """
                import { Box } from @app:policy;
                import { Enemy as Left } from @app:left;
                import { Enemy as Right } from @app:right;
                [Frame] fn frame() -> void {
                    let a = new Box<Left>(new Left(20));
                    let b = new Box<Right>(new Right(22));
                    if a.get().hp + b.get().hp != 42 { let fail = 1 / 0; }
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
        Files.createDirectories(directory());
        Files.write(directory().resolve("pbs-generic-struct-origins.pbx"), result.bytecodeBytes());
    }
}
