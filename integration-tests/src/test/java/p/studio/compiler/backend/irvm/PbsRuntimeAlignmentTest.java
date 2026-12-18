package p.studio.compiler.backend.irvm;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.AppMode;
import p.studio.compiler.messages.BuildingIssueSink;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.messages.FrontendPhaseContext;
import p.studio.compiler.messages.HostAdmissionContext;
import p.studio.compiler.models.BuildStack;
import p.studio.compiler.models.IRBackend;
import p.studio.compiler.models.ProjectDescriptor;
import p.studio.compiler.models.SourceHandle;
import p.studio.compiler.models.SourceKind;
import p.studio.compiler.pbs.PbsFrontendCompiler;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.services.PBSFrontendPhaseService;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.identifiers.ModuleId;
import p.studio.compiler.source.tables.FileTable;
import p.studio.compiler.source.tables.ModuleReference;
import p.studio.compiler.source.tables.NameTable;
import p.studio.compiler.source.tables.ProjectTable;
import p.studio.compiler.utilities.SourceProviderFactory;
import p.studio.test.RustFixtureCompiler;
import p.studio.utilities.logs.LogAggregator;
import p.studio.utilities.structures.ReadOnlyList;

@Tag("integration")
class PbsRuntimeAlignmentTest {
    @TempDir Path temp;

    private static String sdk(String path) throws Exception {
        try (var stream =
                PbsFrontendCompiler.class.getResourceAsStream(
                        "/game/stdlib/1/" + path + "/main.pbs")) {
            assertNotNull(stream);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    static byte[] compile(String name, String source) throws Exception {
        return compile(name, source, SourceKind.SDK_INTERFACE);
    }

    static byte[] compile(String name, String source, SourceKind sourceKind) throws Exception {
        return compile(name, source, sourceKind, "Probe.main");
    }

    static byte[] compile(String name, String source, SourceKind sourceKind, String entryPoint)
            throws Exception {
        var diagnostics = DiagnosticSink.empty();
        var fileId = new FileId(0);
        var ast =
                PbsParser.parse(
                        PbsLexer.lex(source, fileId, diagnostics),
                        fileId,
                        diagnostics,
                        PbsParser.ParseMode.INTERFACE_MODULE);
        var file =
                new PbsFrontendCompiler()
                        .compileParsedFile(
                                fileId,
                                ast,
                                diagnostics,
                                sourceKind,
                                new ModuleId(0),
                                ReadOnlyList.from(
                                        new ModuleReference("core", ReadOnlyList.empty())),
                                HostAdmissionContext.permissiveDefault(),
                                FESurfaceContext.empty(),
                                new NameTable());
        assertFalse(
                diagnostics.hasErrors(),
                () ->
                        diagnostics.stream()
                                .map(d -> d.getCode() + ":" + d.getMessage())
                                .toList()
                                .toString());
        var backend =
                IRBackend.builder()
                        .entryPointCallableName(entryPoint)
                        .entryPointModuleId(new ModuleId(0))
                        .executableFunctions(file.executableFunctions())
                        .globals(file.globals())
                        .modulePool(file.modulePool())
                        .registry(file.registry())
                        .intrinsicPool(file.intrinsicPool())
                        .callableSignatures(file.callableSignatures())
                        .build();
        var module = RustFixtureCompiler.compile(backend);
        var directory = Path.of(System.getProperty("pbs.registryConformanceDirectory"));
        Files.createDirectories(directory);
        Files.write(directory.resolve("pbs-" + name + ".pbx"), module);
        return module;
    }

    @Test
    void numericValuesAndExplicitConversionsReachProductionPbx() throws Exception {
        compile(
                "numeric",
                """
                declare service Probe {
                  fn widen(value: int) -> long { return value as long; }
                  fn contextual() -> long { return 1; }
                  fn receive(value: long) -> long { return value; }
                  fn main() -> long {
                    let large: long = 2147483648;
                    let maximum: long = 9223372036854775807;
                    Probe.contextual();
                    Probe.receive(2147483648);
                    return large + Probe.widen(7);
                  }
                }
                """);
        compile(
                "narrow",
                "declare service Probe { fn main() -> int { let value: long = 2147483648; return value as int; } }");
        compile("float", "declare service Probe { fn main() -> float { return 1.5 + 2.25; } }");
        compile(
                "overflow",
                "declare service Probe { fn main() -> int { return 2147483647 + 1; } }");
    }

    @Test
    void allInputQueriesCompileFromThePublishedFacade() throws Exception {
        var input = sdk("sdk/input");
        for (var button :
                new String[] {
                    "Up", "Down", "Left", "Right", "A", "B", "X", "Y", "L", "R", "Start", "Select"
                }) {
            for (var query : new String[] {"pressed", "released", "down", "hold"}) {
                var type = query.equals("hold") ? "long" : "bool";
                compile(
                        "pad-" + button.toLowerCase() + "-" + query,
                        input
                                + "\ndeclare service Probe { fn select(button: Button) -> Button { return button; } fn main() -> "
                                + type
                                + " { let button = Probe.select(Button."
                                + button
                                + "); return Pad."
                                + query
                                + "(button); } }");
                compile(
                        "pad-" + button.toLowerCase() + "-" + query + "-constant",
                        input
                                + "\ndeclare service Probe { fn main() -> "
                                + type
                                + " { return Pad."
                                + query
                                + "(Button."
                                + button
                                + "); } }");
            }
        }
        for (var query : new String[] {"pressed", "released", "down", "hold", "x", "y"}) {
            var type = Set.of("hold", "x", "y").contains(query) ? "long" : "bool";
            compile(
                    "touch-" + query,
                    input
                            + "\ndeclare service Probe { fn main() -> "
                            + type
                            + " { return Touch."
                            + query
                            + "(); } }");
        }
    }

    @Test
    void completeBuiltinAndTupleGroupsReachProductionPbx() throws Exception {
        compile(
                "vec2",
                """
                [BuiltinType(name = "vec2", version = 1)]
                declare builtin type Vector(pub x: float, pub y: float) {}
                [BuiltinConst(target = "vec2", name = "zero", version = 1)]
                declare const ZERO: Vector;
                declare service Probe {
                  fn echo(value: Vector) -> Vector { return value; }
                  fn main() -> Vector { let vector = Probe.echo(ZERO); return vector; }
                }
                """);
        compile(
                "tuple",
                """
                declare service Probe {
                  fn pair() -> (x: int, y: long) { return (x: 7, y: 8 as long); }
                  fn main() -> (x: int, y: long) { let pair = Probe.pair(); return pair; }
                }
                """);
        compile(
                "named",
                """
                declare global trace: int = 0;
                declare service Probe {
                  fn x() -> int { trace = trace * 10 + 1; return 10; }
                  fn y() -> int { trace = trace * 10 + 2; return 20; }
                  fn combine(x: int, y: int) -> int { return x * 100 + y; }
                  fn main() -> int {
                    trace = 0;
                    let value = Probe.combine apply (y: Probe.y(), x: Probe.x());
                    return trace * 10000 + value;
                  }
                }
                """);
        compile(
                "color",
                sdk("core/color")
                        + "declare service Probe { fn echo(value: Color) -> Color { return value; } fn main() -> Color { return Probe.echo(RED); } }");
        compile(
                "pixel",
                sdk("core/color")
                        + """
                        [BuiltinType(name = "pixel", version = 1)]
                        declare builtin type Pixel(pub x: long, pub y: long, pub color: Color) {}
                        declare service Probe {
                          fn echo(value: Pixel) -> Pixel { return value; }
                          fn main() -> Pixel { let value = new Pixel(12, -34, RED); return Probe.echo(value); }
                        }
                        """);
        compile(
                "string",
                "declare service Probe { fn echo(value: str) -> str { return value; } fn main() -> str { return Probe.echo(\"hello\"); } }");
        compile("division", "declare service Probe { fn main() -> int { return 1 / 0; } }");
        compile(
                "minimum",
                "declare service Probe { fn main() -> long { return -9223372036854775808; } }");
    }

    @Test
    void authoredVec2SupportsFractionalMovement() throws Exception {
        var root = temp.resolve("scene-transform");
        var sourceRoot = root.resolve("src");
        var module = Files.createDirectories(sourceRoot.resolve("app"));
        var source = module.resolve("main.pbs");
        var barrel = module.resolve("mod.barrel");
        Files.writeString(
                source,
                """
                import { Vec2 } from @core:math;
                [Frame] fn frame() -> void {}
                fn main() -> float {
                  let parent = new Vec2(1.5, 2.75);
                  let child = new Vec2(3.125, 4.25);
                  let world = new Vec2(child.x + parent.x, child.y + parent.y);
                  return world.x + world.y;
                }
                """);
        Files.writeString(barrel, "pub fn frame() -> void; pub fn main() -> float;");
        var projects = new ProjectTable();
        var files = new FileTable(1);
        var project =
                projects.register(
                        ProjectDescriptor.builder()
                                .rootPath(root)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.from(sourceRoot))
                                .build());
        for (var path : List.of(source, barrel)) {
            var attrs = Files.readAttributes(path, BasicFileAttributes.class);
            files.register(
                    new SourceHandle(
                            project,
                            root.relativize(path),
                            path,
                            attrs.size(),
                            attrs.lastModifiedTime().toMillis(),
                            SourceProviderFactory.filesystem()));
        }
        var context =
                new FrontendPhaseContext(
                        projects,
                        files,
                        new BuildStack(ReadOnlyList.from(project)),
                        1,
                        AppMode.Game);
        var diagnostics = DiagnosticSink.empty();
        var ir =
                new PBSFrontendPhaseService()
                        .compile(
                                context,
                                diagnostics,
                                LogAggregator.empty(),
                                BuildingIssueSink.empty());
        assertFalse(
                diagnostics.hasErrors(),
                () ->
                        diagnostics.stream()
                                .map(d -> d.getCode() + ":" + d.getMessage())
                                .toList()
                                .toString());
        var entry =
                ir.getExecutableFunctions().stream()
                        .filter(fn -> fn.callableName().equals("main"))
                        .findFirst()
                        .orElseThrow();
        var executable =
                IRBackend.builder()
                        .entryPointCallableName(entry.callableName())
                        .entryPointModuleId(entry.moduleId())
                        .executableFunctions(ir.getExecutableFunctions())
                        .globals(ir.getGlobals())
                        .registry(ir.getRegistry())
                        .intrinsicPool(ir.getIntrinsicPool())
                        .callableSignatures(ir.getCallableSignatures())
                        .build();
        var pbx = RustFixtureCompiler.compile(executable);
        var directory = Path.of(System.getProperty("pbs.registryConformanceDirectory"));
        Files.createDirectories(directory);
        Files.write(directory.resolve("pbs-vec2-scene-transform.pbx"), pbx);
    }
}
