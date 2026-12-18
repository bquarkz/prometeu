package p.studio.compiler.pbs;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.AppMode;
import p.studio.compiler.messages.BuildingIssueSink;
import p.studio.compiler.messages.FrontendPhaseContext;
import p.studio.compiler.models.*;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.linking.PbsLinkErrors;
import p.studio.compiler.pbs.linking.PbsModuleVisibilityValidator;
import p.studio.compiler.pbs.parser.ParseErrors;
import p.studio.compiler.pbs.parser.PbsBarrelParser;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.pbs.semantics.PbsSemanticsErrors;
import p.studio.compiler.services.PBSFrontendPhaseService;
import p.studio.compiler.source.diagnostics.Diagnostic;
import p.studio.compiler.source.diagnostics.DiagnosticPhase;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.identifiers.ProjectId;
import p.studio.compiler.source.tables.FileTable;
import p.studio.compiler.source.tables.ProjectTable;
import p.studio.compiler.utilities.SourceProviderFactory;
import p.studio.utilities.logs.LogAggregator;
import p.studio.utilities.structures.ReadOnlyList;

class PbsGateUSdkInterfaceConformanceTest {

    @TempDir Path tempDir;

    @Test
    void romCollectionsRejectMutationAndIncompatibleRamTypes() throws IOException {
        String map =
                "import {map} from @sdk:collections; fn takesRam(m: map<str, int>) -> void {} ";
        var control =
                compileWorkspaceModule(
                        tempDir.resolve("rom-map-control"),
                        map + "[Frame] fn frame() -> void {}",
                        "pub fn frame() -> void;",
                        1,
                        null);
        assertFalse(control.diagnostics().hasErrors(), control.diagnostics().toString());
        var statements =
                List.of(
                        "v[\"x\"] = 4;",
                        "v.put(\"x\", 4);",
                        "v.remove(\"x\");",
                        "v.clear();",
                        "let copy = new rom_map<str, int>();",
                        "takesRam(v);",
                        "let bad = v[1];");
        for (int i = 0; i < statements.size(); i++) {
            var source =
                    map
                            + "fn probe(v: rom_map<str, int>) -> void { "
                            + statements.get(i)
                            + " } [Frame] fn frame() -> void {}";
            var result =
                    compileWorkspaceModule(
                            tempDir.resolve("rom-map-" + i),
                            source,
                            "pub fn frame() -> void;",
                            1,
                            null);
            assertTrue(result.diagnostics().hasErrors(), statements.get(i));
            assertTrue(
                    result.diagnostics().stream()
                            .filter(d -> d.getSeverity().isError())
                            .noneMatch(d ->
                                    d.getPhase() == DiagnosticPhase.MANIFEST_IMPORT_RESOLUTION),
                    result.diagnostics().toString());
        }
        var arrays =
                List.of(
                        "v[0] = 4;",
                        "v.clear(0);",
                        "let a = new rom_array<int>(2);",
                        "let a: array<int> = v;",
                        "takesRam(v);",
                        "let a: rom_array<int> = [1];");
        for (int i = 0; i < arrays.size(); i++) {
            var source =
                    "fn takesRam(a: array<int>) -> void {} fn probe(v: rom_array<int>) -> void { "
                            + arrays.get(i)
                            + " } [Frame] fn frame() -> void {}";
            var result =
                    compileWorkspaceModule(
                            tempDir.resolve("rom-array-" + i),
                            source,
                            "pub fn frame() -> void;",
                            1,
                            null);
            assertTrue(result.diagnostics().hasErrors(), arrays.get(i));
            assertTrue(
                    result.diagnostics().stream()
                            .filter(d -> d.getSeverity().isError())
                            .noneMatch(d ->
                                    d.getPhase() == DiagnosticPhase.MANIFEST_IMPORT_RESOLUTION),
                    result.diagnostics().toString());
        }
    }

    @Test
    void iterateWorksInsideGenericFunctions() throws IOException {
        var result =
                compileWorkspaceModule(
                        tempDir.resolve("iterate-generic"),
                        """
                        import { list } from @sdk:collections;
                        fn count<T>(values: list<T>) -> int {
                            let countValue = 0;
                            iterate values using value { countValue += 1; }
                            return countValue;
                        }
                        [Frame] fn frame() -> void {
                            let values = new list<int>(); values.add(3); let total = count<int>(values);
                        }
                        """,
                        "pub fn frame() -> void;",
                        1,
                        null);
        assertFalse(
                result.diagnostics().stream().anyMatch(d -> d.getSeverity().isError()),
                () ->
                        result.diagnostics().stream()
                                .map(d -> d.getCode() + ": " + d.getMessage())
                                .toList()
                                .toString());
    }

    @Test
    void iterateListLowersInAWorkspace() throws IOException {
        var result =
                compileWorkspaceModule(
                        tempDir.resolve("iterate-list"),
                        """
                        import { list } from @sdk:collections;
                        fn main() -> int {
                            let values = new list<int>();
                            values.add(1); values.add(2);
                            let total = 0;
                            iterate values using value { total += value; }
                            iterate copy(values) using value { total += value; }
                            return total;
                        }
                        fn copy(values: list<int>) -> list<int> { return values; }
                        [Frame] fn frame() -> void { let observed = main(); }
                        """,
                        "pub fn main() -> int; pub fn frame() -> void;",
                        1,
                        null);
        assertFalse(
                result.diagnostics().stream().anyMatch(d -> d.getSeverity().isError()),
                () ->
                        result.diagnostics().stream()
                                .map(d -> d.getCode() + ": " + d.getMessage())
                                .toList()
                                .toString());
    }

    @Test
    void iterateSnapshotCursorLowersInAWorkspace() throws IOException {
        var result =
                compileWorkspaceModule(
                        tempDir.resolve("iterate-cursor"),
                        """
                        import { list, Cursor } from @sdk:collections;
                        fn main() -> int {
                            let values = new list<int>();
                            values.add(1); values.add(2);
                            let total = 0;
                            iterate values.cursor() using value {
                                if value == 1 { values.clear(); continue; }
                                total += value;
                            }
                            let cursor: Cursor<int> = values.cursor();
                            iterate cursor using value { total += value; }
                            return total;
                        }
                        [Frame] fn frame() -> void { let observed = main(); }
                        """,
                        "pub fn main() -> int; pub fn frame() -> void;",
                        1,
                        null);
        assertFalse(
                result.diagnostics().stream().anyMatch(d -> d.getSeverity().isError()),
                () ->
                        result.diagnostics().stream()
                                .map(d -> d.getCode() + ": " + d.getMessage())
                                .toList()
                                .toString());
    }

    @Test
    void iterateArrayLowersInAWorkspace() throws IOException {
        var result =
                compileWorkspaceModule(
                        tempDir.resolve("iterate-array"),
                        """
                        fn main() -> int {
                            let numbers = new array<int>(3);
                            numbers[0] = 4;
                            numbers[2] = 7;
                            let total = 0;
                            iterate numbers using number { total = total + number; }
                            return total;
                        }
                        [Frame] fn frame() -> void { let observed = main(); }
                        """,
                        "pub fn main() -> int; pub fn frame() -> void;",
                        1,
                        null);
        assertFalse(
                result.diagnostics().stream().anyMatch(d -> d.getSeverity().isError()),
                () ->
                        result.diagnostics().stream()
                                .map(d -> d.getCode() + ": " + d.getMessage())
                                .toList()
                                .toString());
    }

    @Test
    void listAndCursorUseDistributedSdkBodiesAndPrivateDefinitionScopes() throws IOException {
        var result =
                compileWorkspaceModule(
                        tempDir.resolve("list-cursor"),
                        """
                        import { list, Cursor } from @sdk:collections;
                        fn main() -> int {
                            let capacity: int = 0;
                            let values: list<int> = new list(capacity);
                            values.add(20); values.insert(capacity, 22);
                            let snapshot: Cursor<int> = values.cursor();
                            values.clear();
                            return snapshot.current() else 0;
                        }
                        [Frame] fn frame() -> void {let observed=main();}
                        """,
                        "pub fn main() -> int; pub fn frame() -> void;",
                        1,
                        null);
        assertFalse(
                result.diagnostics().stream().anyMatch(d -> d.getSeverity().isError()),
                result.diagnostics().stream()
                        .map(d -> d.getCode() + ":" + d.getMessage())
                        .toList()
                        .toString());
    }

    @Test
    void listApplicationsAndPrivateAdaptersRejectInvalidProjectUses() throws IOException {
        var cases =
                Map.of(
                        "optional", "let values:list<optional int>=new list<optional int>();",
                        "grouped", "let values:list<(optional int)>=new list<(optional int)>();",
                        "arity", "let values:list<int,long>=new list<int,long>();",
                        "context", "let values=new list();",
                        "invariance", "let values:list<long>=new list<int>();",
                        "index", "let values=new list<int>();let invalid=values[1.5];",
                        "storage", "let values=new list<int>();let exposed=values.storage;",
                        "adapter", "let values=new list<int>();let exposed=values._at(0);",
                        "value-promotion",
                                "let values=new list<long>();let value:int=1;values.add(value);");
        for (var entry : cases.entrySet()) {
            var source =
                    "import {list} from @sdk:collections; [Frame] fn frame() -> void {"
                            + entry.getValue()
                            + "}";
            var result =
                    compileWorkspaceModule(
                            tempDir.resolve("list-negative-" + entry.getKey()),
                            source,
                            "pub fn frame() -> void;",
                            1,
                            null);
            assertTrue(result.diagnostics().hasErrors(), entry.getKey());
        }
        var homonym = new PbsFrontendCompiler();
        var diagnostics = DiagnosticSink.empty();
        homonym.compileFile(
                new FileId(200),
                """
                declare struct list<T>(value:T) {}
                fn main() {let values=new list<int>(1);let invalid=values[0];}
                """,
                diagnostics,
                SourceKind.PROJECT);
        assertTrue(diagnostics.stream().anyMatch(d -> d.getCode().equals("E_SEM_ARRAY_RECEIVER")));
        var copied = DiagnosticSink.empty();
        homonym.compileFile(
                new FileId(201),
                """
                [SdkList] declare struct list<T>(value:T) {}
                [StoragePrimitive(name="fail")] fn fake() {}
                """,
                copied,
                SourceKind.PROJECT);
        assertTrue(copied.hasErrors(), "Project attributes cannot acquire SDK bindings");
    }

    @Test
    void linkedRejectsOptionalElementsCapacityAndPrivateProjectAccess() throws IOException {
        var cases =
                Map.ofEntries(
                        Map.entry(
                                "optional",
                                "let xs:linked<optional int>=new linked<optional int>();"),
                        Map.entry(
                                "grouped",
                                "let xs:linked<(optional int)>=new linked<(optional int)>();"),
                        Map.entry("capacity", "let xs=new linked<int>(4);"),
                        Map.entry("context", "let xs=new linked();"),
                        Map.entry("invariance", "let xs:linked<long>=new linked<int>();"),
                        Map.entry("index", "let xs=new linked<int>();let invalid=xs[1.5];"),
                        Map.entry("head", "let xs=new linked<int>();let exposed=xs.head;"),
                        Map.entry("node", "let xs=new linked<int>();let exposed=xs._node(0);"),
                        Map.entry("adapter", "let xs=new linked<int>();let exposed=xs._at(0);"),
                        Map.entry(
                                "payload",
                                "let xs=new linked<long>();let value:int=1;xs.add(value);"),
                        Map.entry("holes", "let xs=new linked<int>();xs.clearAt(0);"),
                        Map.entry("value-remove", "let xs=new linked<int>();xs.remove(42);"));
        for (var entry : cases.entrySet()) {
            var result =
                    compileWorkspaceModule(
                            tempDir.resolve("linked-negative-" + entry.getKey()),
                            "import {linked} from @sdk:collections;[Frame] fn frame()->void {"
                                    + entry.getValue()
                                    + "}",
                            "pub fn frame()->void;",
                            1,
                            null);
            assertTrue(result.diagnostics().hasErrors(), entry.getKey());
        }
        var diagnostics = DiagnosticSink.empty();
        new PbsFrontendCompiler()
                .compileFile(
                        new FileId(202),
                        """
                        declare struct linked<T>(value:T) {}
                        fn main() {let xs=new linked<int>(1);let invalid=xs[0];}
                        """,
                        diagnostics,
                        SourceKind.PROJECT);
        assertTrue(diagnostics.stream().anyMatch(d -> d.getCode().equals("E_SEM_ARRAY_RECEIVER")));
        var copied = DiagnosticSink.empty();
        new PbsFrontendCompiler()
                .compileFile(
                        new FileId(203),
                        """
                        [SdkLinked] declare struct linked<T>(value:T) {}
                        [StoragePrimitive(name="copy")] fn fake() {}
                        """,
                        copied,
                        SourceKind.PROJECT);
        assertTrue(copied.hasErrors());
    }

    @Test
    void stackQueueExportsPreserveCapacityRulesAndRejectIndexing() throws IOException {
        var positive =
                compileWorkspaceModule(
                        tempDir.resolve("stack-queue-positive"),
                        """
                        import {stack as Lifo,queue as Fifo} from @sdk:collections;
                        [Frame]fn frame()->void{let n:int=0;let s:Lifo<int>=new Lifo(n);let q:Fifo<int>=new Fifo<>();s.push(20);q.enqueue(22);}
                        """,
                        "pub fn frame()->void;",
                        1,
                        null);
        assertFalse(positive.diagnostics().hasErrors(), positive.diagnostics().toString());
        for (String type : List.of("stack", "queue")) {
            for (var entry :
                    Map.of(
                                    "optional", "let xs=new " + type + "<optional int>();",
                                    "index", "let xs=new " + type + "<int>();let invalid=xs[0];",
                                    "private",
                                            "let xs=new "
                                                    + type
                                                    + "<int>();let exposed=xs.storage;",
                                    "capacity", "let xs=new " + type + "<int>(true);",
                                    "bounded", "let xs=new " + type + "<int>();xs.reserve(4);")
                            .entrySet()) {
                var negative =
                        compileWorkspaceModule(
                                tempDir.resolve(type + "-negative-" + entry.getKey()),
                                "import {"
                                        + type
                                        + "} from @sdk:collections;[Frame]fn frame()->void{"
                                        + entry.getValue()
                                        + "}",
                                "pub fn frame()->void;",
                                1,
                                null);
                assertTrue(negative.diagnostics().hasErrors(), type + "/" + entry.getKey());
            }
        }
    }

    @Test
    void mapExportsUseOriginCheckedKeyTypingAndPrivateAssociations() throws IOException {
        var positive =
                compileWorkspaceModule(
                        tempDir.resolve("map-positive"),
                        """
                        import {map as Maps,keyval as Entry} from @sdk:collections;
                        [Frame] fn frame()->void{
                            let m:Maps<str,optional int>=new Maps();m["a"]=none;
                            let previous=m.put(new Entry<str,optional int>("a",some(42)));
                            if let value=m["a"]{if (value else 0)!=42{let failure=1/0;}}else{let failure=1/0;}
                        }
                        """,
                        "pub fn frame()->void;",
                        1,
                        null);
        assertFalse(positive.diagnostics().hasErrors(), positive.diagnostics().toString());
        for (var entry :
                Map.of(
                                "optional", "let m=new map<optional int,int>();",
                                "key", "let m=new map<str,int>();m[0]=42;",
                                "private", "let m=new map<int,int>();let exposed=m.buckets;",
                                "association", "let e=new keyval<int,int>(20,22);e.storedKey=0;",
                                "capacity", "let m=new map<int,int>(8);")
                        .entrySet()) {
            var negative =
                    compileWorkspaceModule(
                            tempDir.resolve("map-negative-" + entry.getKey()),
                            "import {map,keyval} from @sdk:collections;[Frame]fn frame()->void{"
                                    + entry.getValue()
                                    + "}",
                            "pub fn frame()->void;",
                            1,
                            null);
            assertTrue(negative.diagnostics().hasErrors(), entry.getKey());
        }
    }

    @Test
    void audioPlaybackAllowsBothDiscardingAndReadingItsStatus() throws IOException {
        var result =
                compileWorkspaceModule(
                        tempDir.resolve("audio-status"),
                        """
                        import { Audio } from @sdk:audio;
                        import { SfxDef } from @core:assets;
                        fn defaultVolume() -> int { return 255; }
                        fn play(sample: SfxDef) -> int {
                            defaultVolume();
                            Audio.play_sample(sample, 0, 255, 128, 1.0);
                            Audio.play_sample(0, 0, 255, 128, 1.0);
                            return Audio.play_sample(sample, 0, 255, 128, 1.0);
                        }
                        [Frame] fn frame() -> void {}
                        """,
                        "pub fn frame() -> void;",
                        1,
                        null);
        assertFalse(
                result.diagnostics().hasErrors(),
                () ->
                        result.diagnostics().stream()
                                .map(Diagnostic::getMessage)
                                .toList()
                                .toString());
        assertEquals(
                List.of("The return value of 'defaultVolume' is unused"),
                result.diagnostics().stream()
                        .filter(d -> d.getCode().equals("W_SEM_IGNORED_VALUE"))
                        .map(Diagnostic::getMessage)
                        .toList());
    }

    @Test
    void removedInputObjectsExplainTheirMigration() throws IOException {
        final var result =
                compileWorkspaceModule(
                        tempDir.resolve("removed-input"),
                        """
                        import { Input } from @sdk:input;
                        fn main() -> void { let button = Input.pad().a(); }
                        """,
                        "pub fn main() -> void;",
                        1,
                        null);
        assertTrue(
                result.diagnostics().stream()
                        .anyMatch(d -> d.getMessage().contains("migrate to Pad.pressed")));
    }

    @Test
    void gateU_shouldClassifySourceKindForInterfaceDeclarations() {
        final var source =
                """
                [BuiltinType(name = "Color", version = 1)]
                declare builtin type Color(
                  pub r: int
                ) {
                }

                declare host Gfx {
                  [Host(module = "gfx2d", name = "draw_pixel", version = 1)]
                  [Capability(name = "gfx2d")]
                  fn draw_pixel(x: int, y: int, color: Color) -> void;
                }
                """;

        final var projectDiagnostics = DiagnosticSink.empty();
        final var projectBackend =
                new PbsFrontendCompiler()
                        .compileFile(
                                new FileId(10), source, projectDiagnostics, SourceKind.PROJECT);
        assertTrue(
                projectDiagnostics.stream()
                        .anyMatch(d ->
                                d.getCode()
                                                .equals(
                                                        ParseErrors.E_PARSE_ATTRIBUTES_NOT_ALLOWED
                                                                .name())
                                        || d.getCode()
                                                .equals(
                                                        ParseErrors.E_PARSE_RESERVED_DECLARATION
                                                                .name())));
        assertEquals(0, projectBackend.functions().size());

        final var sdkDiagnostics = DiagnosticSink.empty();
        final var sdkBackend =
                new PbsFrontendCompiler()
                        .compileFile(
                                new FileId(11), source, sdkDiagnostics, SourceKind.SDK_INTERFACE);
        assertFalse(sdkDiagnostics.hasErrors());
        assertEquals(0, sdkBackend.functions().size());
        assertEquals(1, sdkBackend.reservedMetadata().builtinTypeSurfaces().size());
        assertEquals(1, sdkBackend.reservedMetadata().hostMethodBindings().size());
    }

    @Test
    void gateU_shouldResolveReservedImportsAndRejectMissingReservedModuleDeterministically()
            throws IOException {
        final var positive =
                compileWorkspaceModule(
                        tempDir.resolve("gate-u-reserved-import-positive"),
                        """
                        import { Color } from @core:color;
                        import { Composer } from @sdk:composer;
                        import { Gfx } from @sdk:gfx;
                        import { Pad, Button, Touch } from @sdk:input;
                        import { Assets } from @sdk:asset;
                        import { Log } from @sdk:log;

                        declare contract Renderer {
                          fn render(composer: Composer, gfx: Gfx, color: Color, pad: Pad, button: Button, assets: Assets, log: Log) -> void;
                        }
                        """,
                        "pub contract Renderer;",
                        1,
                        null);
        assertFalse(
                positive.diagnostics().stream()
                        .anyMatch(d ->
                                d.getCode()
                                        .equals(
                                                PbsLinkErrors.E_LINK_IMPORT_MODULE_NOT_FOUND
                                                        .name())));
        assertFalse(
                positive.diagnostics().stream()
                        .anyMatch(d ->
                                d.getCode()
                                        .equals(
                                                PbsLinkErrors.E_LINK_IMPORT_SYMBOL_UNRESOLVED
                                                        .name())));
        assertTrue(
                positive.irBackend().getReservedMetadata().builtinTypeSurfaces().stream()
                        .anyMatch(t -> t.sourceTypeName().equals("Color")));
        assertTrue(
                positive.irBackend().getReservedMetadata().builtinTypeSurfaces().stream()
                        .anyMatch(t ->
                                t.sourceTypeName().equals("LowPad")
                                        && t.canonicalTypeName().equals("input.pad")));
        assertFalse(
                positive.irBackend().getReservedMetadata().builtinConstSurfaces().stream()
                        .anyMatch(c -> c.canonicalTarget().equals("input")));
        assertTrue(
                positive.irBackend().getReservedMetadata().builtinTypeSurfaces().stream()
                        .anyMatch(t ->
                                t.sourceTypeName().equals("LowPad")
                                        && t.intrinsics().stream()
                                                .anyMatch(i ->
                                                        i.canonicalName()
                                                                .equals("input.pad.a.hold"))));
        assertTrue(
                positive.irBackend().getReservedMetadata().hostMethodBindings().stream()
                        .anyMatch(h ->
                                h.ownerName().equals("LowGfx")
                                        && h.abiModule().equals("gfx2d")
                                        && h.abiMethod().equals("clear")
                                        && h.abiVersion() == 1));
        assertTrue(
                positive.irBackend().getReservedMetadata().hostMethodBindings().stream()
                        .anyMatch(h ->
                                h.ownerName().equals("LowComposer")
                                        && h.abiModule().equals("composer")
                                        && h.abiMethod().equals("bind_tilemap_bank")
                                        && h.abiVersion() == 1));
        assertTrue(
                positive.irBackend().getReservedMetadata().hostMethodBindings().stream()
                        .anyMatch(h ->
                                h.ownerName().equals("LowComposer")
                                        && h.abiModule().equals("composer")
                                        && h.abiMethod().equals("unbind_tilemap_bank")
                                        && h.abiVersion() == 1));
        assertTrue(
                positive.irBackend().getReservedMetadata().hostMethodBindings().stream()
                        .anyMatch(h ->
                                h.ownerName().equals("LowComposer")
                                        && h.abiModule().equals("composer")
                                        && h.abiMethod().equals("emit_screen_sprite")
                                        && h.abiVersion() == 1));
        assertTrue(
                positive.irBackend().getReservedMetadata().hostMethodBindings().stream()
                        .anyMatch(h ->
                                h.ownerName().equals("LowLog")
                                        && h.abiModule().equals("log")
                                        && h.abiMethod().equals("emit")
                                        && h.abiVersion() == 1));
        assertTrue(
                positive.irBackend().getReservedMetadata().hostMethodBindings().stream()
                        .anyMatch(h ->
                                h.ownerName().equals("LowLog")
                                        && h.abiModule().equals("log")
                                        && h.abiMethod().equals("enabled")
                                        && h.abiVersion() == 1));
        assertTrue(
                positive.irBackend().getReservedMetadata().hostMethodBindings().stream()
                        .anyMatch(h ->
                                h.ownerName().equals("LowAssets")
                                        && h.abiModule().equals("asset")
                                        && h.abiMethod().equals("load")
                                        && h.abiVersion() == 1
                                        && Objects.equals(h.assetLoweringParam(), 0)));

        final var negative =
                compileWorkspaceModule(
                        tempDir.resolve("gate-u-reserved-import-negative"),
                        """
                        import { Missing } from @sdk:missing;
                        fn run() -> int { return 1; }
                        """,
                        "pub fn run() -> int;",
                        1,
                        d ->
                                d.getCode()
                                        .equals(
                                                PbsLinkErrors.E_LINK_IMPORT_MODULE_NOT_FOUND
                                                        .name()));
        final var missingModule =
                firstDiagnostic(
                        negative.diagnostics(),
                        d ->
                                d.getCode()
                                        .equals(
                                                PbsLinkErrors.E_LINK_IMPORT_MODULE_NOT_FOUND
                                                        .name()));
        assertStableDiagnosticIdentity(
                missingModule,
                PbsLinkErrors.E_LINK_IMPORT_MODULE_NOT_FOUND.name(),
                DiagnosticPhase.LINKING);

        final var lowLogNotPublic =
                compileWorkspaceModule(
                        tempDir.resolve("gate-u-reserved-import-lowlog-hidden"),
                        """
                        import { LowLog } from @sdk:log;
                        fn run() -> int { return 1; }
                        """,
                        "pub fn run() -> int;",
                        1,
                        d ->
                                d.getCode()
                                        .equals(
                                                PbsLinkErrors.E_LINK_IMPORT_SYMBOL_NOT_PUBLIC
                                                        .name()));
        final var notPublic =
                firstDiagnostic(
                        lowLogNotPublic.diagnostics(),
                        d ->
                                d.getCode()
                                        .equals(
                                                PbsLinkErrors.E_LINK_IMPORT_SYMBOL_NOT_PUBLIC
                                                        .name()));
        assertStableDiagnosticIdentity(
                notPublic,
                PbsLinkErrors.E_LINK_IMPORT_SYMBOL_NOT_PUBLIC.name(),
                DiagnosticPhase.LINKING);
    }

    @Test
    void gateU_shouldRejectUnsupportedControlFlowInExecutableSdkServiceBodies() {
        final var diagnostics = DiagnosticSink.empty();
        new PbsFrontendCompiler()
                .compileFile(
                        new FileId(60),
                        """
                        [BuiltinType(name = "input", version = 1)]
                        declare builtin type InputType() {
                          [IntrinsicCall(name = "touch", version = 1)]
                          fn touch() -> InputTouch;
                        }

                        [BuiltinType(name = "input.touch", version = 1)]
                        declare builtin type InputTouch() {
                          [IntrinsicCall(name = "x", version = 1)]
                          fn x() -> int;
                        }

                        declare service Input {
                          fn touch() -> InputTouch {
                            if (true) {
                              return InputType.touch();
                            }
                            return InputType.touch();
                          }
                        }
                        """,
                        diagnostics,
                        SourceKind.SDK_INTERFACE);

        final var diagnostic =
                firstDiagnostic(
                        diagnostics,
                        d ->
                                d.getCode()
                                        .equals(
                                                PbsSemanticsErrors
                                                        .E_SEM_SDK_EXEC_SERVICE_UNSUPPORTED_CONSTRUCT
                                                        .name()));
        assertStableDiagnosticIdentity(
                diagnostic,
                PbsSemanticsErrors.E_SEM_SDK_EXEC_SERVICE_UNSUPPORTED_CONSTRUCT.name(),
                DiagnosticPhase.STATIC_SEMANTICS);
    }

    @Test
    void gateU_shouldParseReservedDeclarationsInInterfaceModeOnly() {
        final var source =
                """
                declare host Gfx {
                  fn draw_pixel(x: int, y: int) -> void;
                }
                """;
        final var interfaceDiagnostics = DiagnosticSink.empty();
        final var interfaceAst =
                PbsParser.parse(
                        PbsLexer.lex(source, new FileId(20), interfaceDiagnostics),
                        new FileId(20),
                        interfaceDiagnostics,
                        PbsParser.ParseMode.INTERFACE_MODULE);
        assertFalse(interfaceDiagnostics.hasErrors());
        assertEquals(1, interfaceAst.topDecls().size());
        assertInstanceOf(PbsAst.HostDecl.class, interfaceAst.topDecls().getFirst());

        final var ordinaryDiagnostics = DiagnosticSink.empty();
        PbsParser.parse(
                PbsLexer.lex(source, new FileId(21), ordinaryDiagnostics),
                new FileId(21),
                ordinaryDiagnostics,
                PbsParser.ParseMode.ORDINARY);
        final var reservedDeclDiagnostic =
                firstDiagnostic(
                        ordinaryDiagnostics,
                        d -> d.getCode().equals(ParseErrors.E_PARSE_RESERVED_DECLARATION.name()));
        assertStableDiagnosticIdentity(
                reservedDeclDiagnostic,
                ParseErrors.E_PARSE_RESERVED_DECLARATION.name(),
                DiagnosticPhase.SYNTAX);
    }

    @Test
    void gateU_shouldValidateAndLinkHostBuiltinShellsWithDeterministicFailures() {
        final var sourceId = new FileId(30);
        final var barrelId = new FileId(31);
        final var source =
                """
                [BuiltinType(name = "Color", version = 1)]
                declare builtin type Color(
                  pub r: int
                ) {
                }

                declare host Gfx {
                  [Host(module = "gfx2d", name = "draw_pixel", version = 1)]
                  [Capability(name = "gfx2d")]
                  fn draw_pixel(x: int, y: int, color: Color) -> void;
                }
                """;
        final var semanticsDiagnostics = DiagnosticSink.empty();
        new PbsFrontendCompiler()
                .compileFile(sourceId, source, semanticsDiagnostics, SourceKind.SDK_INTERFACE);
        assertFalse(semanticsDiagnostics.hasErrors());

        final var linkDiagnostics = DiagnosticSink.empty();
        final var sourceAst =
                PbsParser.parse(
                        PbsLexer.lex(source, sourceId, linkDiagnostics),
                        sourceId,
                        linkDiagnostics,
                        PbsParser.ParseMode.INTERFACE_MODULE);
        final var validBarrelAst =
                PbsBarrelParser.parse(
                        PbsLexer.lex(
                                "pub struct Color;\npub host Gfx;\n", barrelId, linkDiagnostics),
                        barrelId,
                        linkDiagnostics);
        final var validModule =
                new PbsModuleVisibilityValidator.ModuleUnit(
                        new PbsModuleVisibilityValidator.ModuleCoordinates(
                                "sdk", ReadOnlyList.wrap(List.of("gfx"))),
                        ReadOnlyList.wrap(
                                List.of(
                                        new PbsModuleVisibilityValidator.SourceFile(
                                                sourceId, sourceAst))),
                        ReadOnlyList.wrap(
                                List.of(
                                        new PbsModuleVisibilityValidator.BarrelFile(
                                                barrelId, validBarrelAst))));
        new PbsModuleVisibilityValidator()
                .validate(ReadOnlyList.wrap(List.of(validModule)), linkDiagnostics);
        assertFalse(
                linkDiagnostics.stream()
                        .anyMatch(d ->
                                d.getCode()
                                        .equals(
                                                PbsLinkErrors.E_LINK_UNRESOLVED_BARREL_ENTRY
                                                        .name())));

        final var negativeSemanticsDiagnostics = DiagnosticSink.empty();
        new PbsFrontendCompiler()
                .compileFile(
                        new FileId(32),
                        "fn run() -> int { return 1; }",
                        negativeSemanticsDiagnostics,
                        SourceKind.SDK_INTERFACE);
        assertFalse(
                negativeSemanticsDiagnostics.hasErrors(),
                "SDK modules retain ordinary executable function bodies");

        final var negativeLinkDiagnostics = DiagnosticSink.empty();
        final var invalidBarrelAst =
                PbsBarrelParser.parse(
                        PbsLexer.lex("pub host Missing;", new FileId(33), negativeLinkDiagnostics),
                        new FileId(33),
                        negativeLinkDiagnostics);
        final var invalidModule =
                new PbsModuleVisibilityValidator.ModuleUnit(
                        new PbsModuleVisibilityValidator.ModuleCoordinates(
                                "sdk", ReadOnlyList.wrap(List.of("gfx"))),
                        ReadOnlyList.wrap(
                                List.of(
                                        new PbsModuleVisibilityValidator.SourceFile(
                                                sourceId, sourceAst))),
                        ReadOnlyList.wrap(
                                List.of(
                                        new PbsModuleVisibilityValidator.BarrelFile(
                                                new FileId(33), invalidBarrelAst))));
        new PbsModuleVisibilityValidator()
                .validate(ReadOnlyList.wrap(List.of(invalidModule)), negativeLinkDiagnostics);
        final var unresolvedBarrel =
                firstDiagnostic(
                        negativeLinkDiagnostics,
                        d ->
                                d.getCode()
                                        .equals(
                                                PbsLinkErrors.E_LINK_UNRESOLVED_BARREL_ENTRY
                                                        .name()));
        assertStableDiagnosticIdentity(
                unresolvedBarrel,
                PbsLinkErrors.E_LINK_UNRESOLVED_BARREL_ENTRY.name(),
                DiagnosticPhase.LINKING);
    }

    @Test
    void gateU_shouldExposeReservedMetadataAndRejectInvalidBuiltinLayoutAtSemantics() {
        final var validSource =
                """
                [BuiltinType(name = "Color", version = 1)]
                declare builtin type Color(
                  pub r: int,
                  pub g: int
                ) {
                  [IntrinsicCall(name = "core.color.pack", version = 1)]
                  fn pack() -> int;
                }

                declare host Gfx {
                  [Host(module = "gfx2d", name = "draw_pixel", version = 1)]
                  [Capability(name = "gfx2d")]
                  fn draw_pixel(x: int, y: int, color: Color) -> void;
                }

                [BuiltinConst(target = "Color", name = "white", version = 1)]
                declare const WHITE: Color;
                """;
        final var validDiagnostics = DiagnosticSink.empty();
        final var validBackend =
                new PbsFrontendCompiler()
                        .compileFile(
                                new FileId(40),
                                validSource,
                                validDiagnostics,
                                SourceKind.SDK_INTERFACE);
        assertFalse(validDiagnostics.hasErrors());
        assertEquals(1, validBackend.reservedMetadata().builtinTypeSurfaces().size());
        assertEquals(1, validBackend.reservedMetadata().hostMethodBindings().size());
        assertEquals(1, validBackend.reservedMetadata().builtinConstSurfaces().size());

        final var invalidSource =
                """
                declare struct RGBA(raw: int);
                [BuiltinType(name = "Color", version = 1)]
                declare builtin type Color(
                  pub raw: RGBA
                ) {
                }
                """;
        final var invalidDiagnostics = DiagnosticSink.empty();
        new PbsFrontendCompiler()
                .compileFile(
                        new FileId(41),
                        invalidSource,
                        invalidDiagnostics,
                        SourceKind.SDK_INTERFACE);
        final var invalidLayout =
                firstDiagnostic(
                        invalidDiagnostics,
                        d ->
                                d.getCode()
                                        .equals(
                                                PbsSemanticsErrors
                                                        .E_SEM_BUILTIN_LAYOUT_FIELD_TYPE_NOT_ADMISSIBLE
                                                        .name()));
        assertStableDiagnosticIdentity(
                invalidLayout,
                PbsSemanticsErrors.E_SEM_BUILTIN_LAYOUT_FIELD_TYPE_NOT_ADMISSIBLE.name(),
                DiagnosticPhase.STATIC_SEMANTICS);
    }

    @Test
    void gateU_shouldEmitHostAdmissionDiagnosticForMissingCapabilityMetadata() {
        final var source =
                """
                declare host Gfx {
                  [Host(module = "gfx2d", name = "draw_pixel", version = 1)]
                  fn draw_pixel(x: int, y: int) -> void;
                }
                """;
        final var diagnostics = DiagnosticSink.empty();

        new PbsFrontendCompiler()
                .compileFile(new FileId(42), source, diagnostics, SourceKind.SDK_INTERFACE);

        final var hostAdmission =
                firstDiagnostic(
                        diagnostics,
                        d ->
                                d.getCode()
                                        .equals(
                                                PbsHostAdmissionErrors
                                                        .E_HOST_MISSING_REQUIRED_CAPABILITY
                                                        .name()));
        assertStableDiagnosticIdentity(
                hostAdmission,
                PbsHostAdmissionErrors.E_HOST_MISSING_REQUIRED_CAPABILITY.name(),
                DiagnosticPhase.HOST_ADMISSION);
    }

    @Test
    void gateU_shouldAcceptLowAssetsInterfaceSurfaceAndExposeCanonicalAssetBindings() {
        final var source =
                """
                declare host LowAssets {
                  [Host(module = "asset", name = "load", version = 1)]
                  [Capability(name = "asset")]
                  [AssetLowering(param = 0)]
                  fn load(addressable: Addressable, slot: int) -> (status: int, loading_handle: int);

                  [Host(module = "asset", name = "status", version = 1)]
                  [Capability(name = "asset")]
                  fn status(loading_handle: int) -> int;

                  [Host(module = "asset", name = "commit", version = 1)]
                  [Capability(name = "asset")]
                  fn commit(loading_handle: int) -> int;

                  [Host(module = "asset", name = "cancel", version = 1)]
                  [Capability(name = "asset")]
                  fn cancel(loading_handle: int) -> int;
                }
                """;

        final var diagnostics = DiagnosticSink.empty();
        final var backend =
                new PbsFrontendCompiler()
                        .compileFile(new FileId(43), source, diagnostics, SourceKind.SDK_INTERFACE);

        assertFalse(
                diagnostics.hasErrors(),
                diagnostics.stream().map(Object::toString).toList().toString());
        assertEquals(4, backend.reservedMetadata().hostMethodBindings().size());
        assertEquals(1, backend.reservedMetadata().requiredCapabilities().size());
        assertEquals("asset", backend.reservedMetadata().requiredCapabilities().getFirst());
        assertTrue(
                backend.reservedMetadata().hostMethodBindings().stream()
                        .anyMatch(h ->
                                h.ownerName().equals("LowAssets")
                                        && Objects.equals(h.assetLoweringParam(), 0)
                                        && h.abiModule().equals("asset")
                                        && h.abiMethod().equals("load")
                                        && h.abiVersion() == 1
                                        && h.retSlots() == 2));
    }

    private WorkspaceCompileResult compileWorkspaceModule(
            final Path projectRoot,
            final String sourceContent,
            final String barrelContent,
            final int stdlibVersion,
            final Predicate<Diagnostic> awaitedDiagnostic)
            throws IOException {
        final var sourceRoot = projectRoot.resolve("src");
        final var modulePath = sourceRoot.resolve("app");
        Files.createDirectories(modulePath);

        final var sourceFile = modulePath.resolve("source.pbs");
        final var barrelFile = modulePath.resolve("mod.barrel");
        Files.writeString(sourceFile, sourceContent);
        Files.writeString(barrelFile, barrelContent);

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());

        registerFile(projectId, projectRoot, sourceFile, fileTable);
        registerFile(projectId, projectRoot, barrelFile, fileTable);

        final var context =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        stdlibVersion,
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();

        final var irBackend =
                new PBSFrontendPhaseService()
                        .compile(
                                context,
                                diagnostics,
                                LogAggregator.empty(),
                                BuildingIssueSink.empty());

        if (awaitedDiagnostic != null) {
            assertTrue(diagnostics.stream().anyMatch(awaitedDiagnostic));
        }

        return new WorkspaceCompileResult(irBackend, diagnostics);
    }

    private void registerFile(
            final ProjectId projectId,
            final Path projectRoot,
            final Path file,
            final FileTable fileTable)
            throws IOException {
        final BasicFileAttributes attributes =
                Files.readAttributes(file, BasicFileAttributes.class);
        fileTable.register(
                new SourceHandle(
                        projectId,
                        projectRoot.relativize(file),
                        file,
                        attributes.size(),
                        attributes.lastModifiedTime().toMillis(),
                        SourceProviderFactory.filesystem()));
    }

    private Diagnostic firstDiagnostic(
            final DiagnosticSink diagnostics, final Predicate<Diagnostic> filter) {
        final Optional<Diagnostic> match = diagnostics.stream().filter(filter).findFirst();
        assertTrue(match.isPresent());
        return match.get();
    }

    private void assertStableDiagnosticIdentity(
            final Diagnostic diagnostic, final String code, final DiagnosticPhase phase) {
        assertNotNull(diagnostic);
        assertEquals(code, diagnostic.getCode());
        assertEquals(phase, diagnostic.getPhase());
        assertEquals(code, diagnostic.getTemplateId());
        assertNotNull(diagnostic.getSpan());
        assertNotNull(diagnostic.getSpan().getFileId());
    }

    private record WorkspaceCompileResult(IRBackend irBackend, DiagnosticSink diagnostics) {}
}
