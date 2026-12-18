package p.studio.compiler.backend.irvm;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.compiler.messages.BuilderPipelineConfig;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.messages.HostAdmissionContext;
import p.studio.compiler.models.BuilderPipelineContext;
import p.studio.compiler.models.IRBackend;
import p.studio.compiler.models.IRBackendExecutableFunction;
import p.studio.compiler.models.IRBackendExecutableFunction.Instruction;
import p.studio.compiler.models.IRBackendFile;
import p.studio.compiler.models.SourceKind;
import p.studio.compiler.pbs.PbsFrontendCompiler;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.CallableId;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.identifiers.ModuleId;
import p.studio.compiler.source.tables.CallableSignatureRef;
import p.studio.compiler.source.tables.ModuleReference;
import p.studio.compiler.source.tables.NameTable;
import p.studio.test.PbxInspector;
import p.studio.test.RustBackendPipeline;
import p.studio.test.RustFixtureCompiler;
import p.studio.utilities.logs.LogAggregator;
import p.studio.utilities.structures.ReadOnlyList;

@Tag("integration")
class PbsRuntimeRandomTest {
    static String sdk() throws Exception {
        try (var stream =
                PbsFrontendCompiler.class.getResourceAsStream(
                        "/game/stdlib/1/sdk/random/main.pbs")) {
            assertNotNull(stream);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void mixedCallsPreserveAliasing() throws Exception {
        for (var suffix : new String[] {""}) {
            PbsRuntimeAlignmentTest.compile(
                    "random-mixed" + suffix,
                    sdk()
                            + """
                            declare service Probe {
                              fn main() -> (a: float, b: long, c: long) {
                                let rng = random.new(42 as long);
                                let alias = rng;
                                random.next(rng);
                                let a = random.nextf(alias);
                                let b = random.range(rng, -7 as long, -6 as long);
                                let c = random.next(alias);
                                return (a: a, b: b, c: c);
                              }
                            }
                            """);
        }
    }

    private static void pair(String name, String source) throws Exception {
        for (var suffix : new String[] {""}) compile("random-" + name + suffix, source);
    }

    static void compile(String name, String source) throws Exception {
        var diagnostics = DiagnosticSink.empty();
        var sdkId = new FileId(1);
        var fileId = new FileId(0);
        var names = new NameTable();
        var modules =
                ReadOnlyList.from(
                        new ModuleReference("test", ReadOnlyList.from("client")),
                        new ModuleReference("sdk", ReadOnlyList.from("random")));
        var sdkAst =
                PbsParser.parse(
                        PbsLexer.lex(sdk(), sdkId, diagnostics),
                        sdkId,
                        diagnostics,
                        PbsParser.ParseMode.INTERFACE_MODULE);
        var provider =
                new PbsFrontendCompiler()
                        .compileParsedFile(
                                sdkId,
                                sdkAst,
                                diagnostics,
                                SourceKind.SDK_INTERFACE,
                                new ModuleId(1),
                                modules,
                                HostAdmissionContext.permissiveDefault(),
                                FESurfaceContext.empty(),
                                names);
        var imported = new ArrayList<PbsFrontendCompiler.ImportedCallableSurface>();
        for (var signature : provider.callableSignatures()) {
            var executable =
                    provider.executableFunctions().stream()
                            .filter(f -> f.callableName().equals(signature.callableName()))
                            .findFirst()
                            .orElseThrow();
            var method =
                    signature
                            .callableName()
                            .substring(signature.callableName().lastIndexOf('.') + 1);
            String type =
                    switch (method) {
                        case "new" -> "Random";
                        case "nextf" -> "float";
                        case "$instance" -> "random";
                        default -> "long";
                    };
            imported.add(
                    new PbsFrontendCompiler.ImportedCallableSurface(
                            new ModuleId(1),
                            signature.callableName(),
                            signature.arity(),
                            executable.returnSlots(),
                            PbsAst.ReturnKind.PLAIN,
                            PbsAst.TypeRef.simple(type, sdkAst.span()),
                            signature.typeShape()));
        }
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
                                SourceKind.PROJECT,
                                new ModuleId(0),
                                modules,
                                HostAdmissionContext.permissiveDefault(),
                                FESurfaceContext.empty(),
                                names,
                                sdkAst.topDecls(),
                                ReadOnlyList.wrap(imported),
                                ReadOnlyList.empty(),
                                provider.reservedMetadata(),
                                Map.of());
        assertFalse(
                diagnostics.hasErrors(),
                () ->
                        name
                                + ": "
                                + diagnostics.stream()
                                        .map(d -> d.getCode() + ":" + d.getMessage())
                                        .toList());
        var functions = new ArrayList<>(file.executableFunctions().asList());
        var signatures = new ArrayList<>(file.callableSignatures().asList());
        String entry = "Probe.main";
        var initializer =
                functions.stream()
                        .filter(f -> f.callableName().startsWith("__pbs.file_init$"))
                        .findFirst();
        if (initializer.isPresent()) {
            var main =
                    functions.stream()
                            .filter(f -> f.callableName().equals("Probe.main"))
                            .findFirst()
                            .orElseThrow();
            var init = initializer.get();
            var id = new CallableId(signatures.size());
            entry = "$test.entry";
            int returns = main.returnSlots();
            signatures.add(new CallableSignatureRef(new ModuleId(0), entry, 0, "test"));
            var instructions =
                    ReadOnlyList.from(
                            new Instruction(
                                    IRBackendExecutableFunction.InstructionKind.CALL_FUNC,
                                    new ModuleId(0),
                                    init.callableName(),
                                    init.callableId(),
                                    null,
                                    null,
                                    0,
                                    0,
                                    init.span()),
                            new Instruction(
                                    IRBackendExecutableFunction.InstructionKind.CALL_FUNC,
                                    new ModuleId(0),
                                    main.callableName(),
                                    main.callableId(),
                                    null,
                                    null,
                                    0,
                                    returns,
                                    main.span()),
                            new Instruction(
                                    IRBackendExecutableFunction.InstructionKind.RET,
                                    "",
                                    null,
                                    null,
                                    main.span()));
            functions.add(
                    new IRBackendExecutableFunction(
                            fileId,
                            new ModuleId(0),
                            entry,
                            id,
                            0,
                            0,
                            0,
                            0,
                            returns,
                            returns,
                            instructions,
                            main.span(),
                            main.metadata()));
        }
        var client =
                new IRBackendFile(
                        file.fileId(),
                        file.functions(),
                        file.syntheticFunctions(),
                        file.globals(),
                        ReadOnlyList.wrap(functions),
                        file.reservedMetadata(),
                        file.modulePool(),
                        ReadOnlyList.wrap(signatures),
                        file.intrinsicPool(),
                        null,
                        file.registry());
        var aggregator = IRBackend.aggregator();
        aggregator.merge(provider);
        aggregator.merge(client);
        var backend =
                aggregator.entryPointCallableName(entry).entryPointModuleId(new ModuleId(0)).emit();
        var module = RustFixtureCompiler.compile(backend);
        if (name.startsWith("random-null") || name.startsWith("random-typed-null"))
            module = withInjectedNull(module);
        if (name.startsWith("random-gc")) module = RustFixtureCompiler.withTestSafepoint(module);
        Files.write(
                Path.of(
                        System.getProperty("pbs.registryConformanceDirectory"),
                        "pbs-" + name + ".pbx"),
                module);
    }

    // Suppress the unique field store in the controlled provider constructor.
    private static byte[] withInjectedNull(byte[] pbx) {
        var image = PbxInspector.inspect(pbx);
        int functionId = -1;
        for (var entry : image.path("debug").path("function_names")) {
            if (entry.get(1).asText().contains("Empty.$ctor.create")) {
                assertEquals(-1, functionId, "unique constructor");
                functionId = entry.get(0).asInt();
            }
        }
        assertTrue(functionId >= 0, "constructor present");
        var function = image.path("functions").get(functionId);
        int codeOffset = RustFixtureCompiler.codeSectionOffset(pbx);
        byte[] result = pbx.clone();
        int replaced = 0;
        for (var instruction : function.path("instructions")) {
            int pc = codeOffset + instruction.path("pc").asInt();
            if (result[pc] == (byte) 0xa2
                    && result[pc + 1] == 0
                    && ByteBuffer.wrap(result, pc + 6, 4).order(ByteOrder.LITTLE_ENDIAN).getInt()
                            == 0) {
                Arrays.fill(result, pc, pc + 10, (byte) 0);
                result[pc] = 0x11;
                result[pc + 2] = 0x11;
                replaced++;
            }
        }
        assertEquals(1, replaced, "unique controlled provider field store");
        return result;
    }

    @Test
    void providerSeedVectors() throws Exception {
        String corpus;
        try (var stream =
                PbsRuntimeRandomTest.class.getResourceAsStream("/random/random-conformance.tsv")) {
            assertNotNull(stream);
            corpus = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        var manifest = new StringBuilder();
        int index = 0;
        for (var row : corpus.lines().skip(1).toList()) {
            var parts = row.split("\\s+");
            for (var kind : new String[] {"next", "nextf"}) {
                String type = kind.equals("next") ? "long" : "float";
                int draw = Integer.parseInt(parts[1]);
                String name = "vector-" + index++;
                pair(
                        name,
                        "declare service Probe { fn main() -> "
                                + type
                                + " { let seed: long = "
                                + parts[0]
                                + "; let rng = random.new(seed); "
                                + "random.next(rng);".repeat(draw - 1)
                                + "return random."
                                + kind
                                + "(rng); } }");
                for (var suffix : new String[] {""})
                    manifest.append("pbs-random-")
                            .append(name)
                            .append(suffix)
                            .append(" ")
                            .append(
                                    kind.equals("next")
                                            ? "l:" + parts[3]
                                            : "f:" + parts[4].toLowerCase())
                            .append(" ")
                            .append(draw)
                            .append("\n");
            }
        }
        assertEquals(96, index);
        Files.writeString(
                Path.of(
                        System.getProperty("pbs.registryConformanceDirectory"),
                        "random-vectors.tsv"),
                manifest);
    }

    @Test
    void storageAndIndependentStreams() throws Exception {
        pair(
                "storage",
                """
                declare struct Empty(pub value: Random) { ctor create() { this.value = random.new(9223372036854775807); } } declare global saved: Random = new Empty.create().value;
                declare struct Box(pub value: Random);
                fn echo(rng: Random) -> Random { return rng; }
                fn capture(rng: Random) -> Fn() -> long { return fn [rng]() -> long { return random.next(rng); }; }
                declare service Probe {
                  fn main() -> (a: long, b: long, c: long, d: long, e: long) {
                    let rng = random.new(42 as long);
                    saved = echo(rng);
                    let box = new Box(saved);
                    let values: array<Random> = [box.value];
                    let draw = capture(rng);
                    let a = random.next(saved);
                    let b = random.next(box.value);
                    if let value = values[0] {
                      let c = random.next(value);
                      let d = draw();
                      let other = random.new(42 as long);
                      let e = random.next(other);
                      return (a: a, b: b, c: c, d: d, e: e);
                    }
                    return (0 as long, 0 as long, 0 as long, 0 as long, 0 as long);
                  }
                }
                """);
        pair(
                "named",
                """
                declare global trace: int = 0;
                declare struct Empty(pub value: Random) { ctor create() { this.value = random.new(9223372036854775807); } } declare global rng: Random = new Empty.create().value;
                declare service Probe {
                  fn receiver() -> Random { trace = trace * 10 + 1; return rng; }
                  fn low() -> long { trace = trace * 10 + 2; random.next(rng); return -7; }
                  fn high() -> long { trace = trace * 10 + 3; random.next(rng); return -6; }
                  fn main() -> (trace: int, value: long, next: long) {
                    rng = random.new(42 as long); trace = 0;
                    let value = random.range apply (max: Probe.high(), rng: Probe.receiver(), min: Probe.low());
                    return (trace: trace, value: value, next: random.next(rng));
                  }
                }
                """);
        pair(
                "positional",
                """
                declare global trace: int = 0;
                declare struct Empty(pub value: Random) { ctor create() { this.value = random.new(9223372036854775807); } } declare global rng: Random = new Empty.create().value;
                declare service Probe {
                  fn receiver() -> Random { trace = trace * 10 + 1; return rng; }
                  fn low() -> long { trace = trace * 10 + 2; random.next(rng); return -7; }
                  fn high() -> long { trace = trace * 10 + 3; random.next(rng); return -6; }
                  fn main() -> (trace: int, value: long, next: long) {
                    rng = random.new(42 as long); trace = 0;
                    let value = random.range(Probe.receiver(), Probe.low(), Probe.high());
                    return (trace: trace, value: value, next: random.next(rng));
                  }
                }
                """);
    }

    @Test
    void rangeBoundsAndControlledProviderNulls() throws Exception {
        String[][] bounds = {
            {"0", "1"},
            {"-10", "-3"},
            {"-10", "10"},
            {"0", "16"},
            {"-9223372036854775808", "0"},
            {"-1", "9223372036854775807"},
            {"-9223372036854775808", "9223372036854775807"},
            {"5", "5"},
            {"6", "5"}
        };
        for (int i = 0; i < bounds.length; i++)
            pair(
                    "range-" + i,
                    "declare service Probe { fn main() -> long { let rng = random.new(42 as long); let low: long = "
                            + bounds[i][0]
                            + "; let high: long = "
                            + bounds[i][1]
                            + "; return random.range(rng, low, high); } }");
        pair(
                "rejection",
                """
                declare service Probe { fn main() -> (value: long, next: long) {
                  let rng = random.new(42 as long); random.next(rng);
                  let low: long = -9223372036854775808; let value = random.range(rng, low, 1 as long);
                  return (value: value, next: random.next(rng));
                } }
                """);
        pair(
                "null",
                "declare struct Empty(pub value: Random) { ctor create() { this.value = random.new(9223372036854775807); } } declare global empty: Random = new Empty.create().value; declare service Probe { fn main() -> long { return random.next(empty); } }");
        pair(
                "typed-null",
                """
                declare struct Empty(pub value: Random) { ctor create() { this.value = random.new(9223372036854775807); } } declare global empty: Random = new Empty.create().value;
                declare service Probe { fn main() -> long {
                  let values: array<Random> = [empty];
                  if let value = values[0] { return random.next(value); }
                  return 99;
                } }
                """);
    }

    @Test
    void installedSdkImportsAndAliases(@TempDir Path root) throws Exception {
        Files.createDirectories(root.resolve("src"));
        Files.writeString(
                root.resolve("prometeu.json"),
                """
                {"name":"app","version":"1.0.0","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[]}
                """);
        Files.writeString(root.resolve("src/mod.barrel"), "pub fn frame() -> void;");
        Files.writeString(
                root.resolve("src/main.pbs"),
                """
                import { Random as Generator, random as rng } from @sdk:random;
                fn echo(value: Generator) -> Generator { return value; }
                [Frame]
                fn frame() -> void {
                    let generator: Generator = rng.new(42 as long);
                    let expected: long = -8740965581747508376;
                    if rng.next(echo(generator)) != expected { let fail = 1 / 0; }
                    if rng.range(generator, -7 as long, -6 as long) != -7 as long { let fail = 1 / 0; }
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
                        "pbs-random-import.pbx"),
                result.bytecodeBytes());
    }

    @Test
    void referencesSurviveCollection() throws Exception {
        pair(
                "gc",
                """
                declare struct Box(pub value: Random);
                fn make() -> (items: array<Random>, draw: Fn() -> long, box: Box) {
                    let rng = random.new(42 as long);
                    let items: array<Random> = [rng];
                    let draw = fn [rng]() -> long { return random.next(rng); };
                    return (items: items, draw: draw, box: new Box(rng));
                }
                declare service Probe {
                    fn garbage() { random.new(1 as long); }
                    fn collect() { let marker = 314159; }
                    fn main() -> (a: long, b: long, c: long) {
                        let roots = make();
                        for i: int from 0 until 1100 { Probe.garbage(); }
                        Probe.collect();
                        if let rng = roots.items[0] {
                            let a = random.next(rng);
                            let draw = roots.draw;
                            let b = draw();
                            let c = random.next(roots.box.value);
                            return (a: a, b: b, c: c);
                        }
                        return (0 as long, 0 as long, 0 as long);
                    }
                }
                """);
    }
}
