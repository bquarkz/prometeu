package p.studio.lsp.services.compiler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.atomic.AtomicInteger;
import org.eclipse.lsp4j.Position;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.compiler.FrontendRegistryService;
import p.studio.compiler.messages.BuildingIssueSink;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.messages.FrontendPhaseContext;
import p.studio.compiler.models.FrontendBundledSources;
import p.studio.compiler.models.FrontendDocumentLayout;
import p.studio.compiler.models.FrontendDocumentLayout.Indentation;
import p.studio.compiler.models.FrontendSpec;
import p.studio.compiler.models.IRBackend;
import p.studio.compiler.services.FrontendCodeAction;
import p.studio.compiler.services.FrontendDocumentRequest;
import p.studio.compiler.services.FrontendEditorialContext;
import p.studio.compiler.services.FrontendLanguageService;
import p.studio.compiler.services.FrontendPhaseService;
import p.studio.compiler.services.FrontendProvider;
import p.studio.compiler.services.FrontendRenameEdit;
import p.studio.compiler.services.FrontendRenameResult;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.lsp.messages.BaselineCodeActionDiagnostic;
import p.studio.lsp.messages.BaselineDocumentSymbolKind;
import p.studio.lsp.messages.BaselineIssueSeverity;
import p.studio.lsp.messages.BaselineTokenStyle;
import p.studio.lsp.messages.BaselineVisualTheme;
import p.studio.lsp.messages.BaselineWorkspaceSymbol;
import p.studio.lsp.messages.DocumentPosition;
import p.studio.lsp.messages.LspProjectContext;
import p.studio.lsp.services.protocol.mapping.Lsp4jProtocolMessageMapper;
import p.studio.utilities.logs.LogAggregator;
import p.studio.utilities.structures.ReadOnlySet;

class CompilerLanguageServiceBridgeTest {

    @Test
    void localizedHoverKeepsSignatureAndUsesDeclaringCoreModule(@TempDir Path root)
            throws Exception {
        root = root.toRealPath();
        Files.writeString(
                root.resolve("prometeu.json"),
                """
                {"name":"app","version":"1.0.0","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,
                 "app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[]}
                """);
        var src = Files.createDirectory(root.resolve("src"));
        String text =
                "import { Color } from @core:color;\nfn sample() -> Color { return Color.rgb(1, 2, 3); }\n";
        var path = Files.writeString(src.resolve("main.pbs"), text);
        Files.writeString(src.resolve("mod.barrel"), "pub fn sample() -> Color;\n");
        var context = new LspProjectContext("app", "pbs", root);
        var bridge = new CompilerLanguageServiceBridge();
        var source = bridge.currentSource(context, path).orElseThrow();
        var position = new DocumentPositionMapper(text).positionOf(text.indexOf("rgb("));
        assertTrue(
                bridge.hover(
                                context,
                                path.toUri().toString(),
                                text,
                                position.line(),
                                position.character())
                        .markdown()
                        .contains("rgb"));
        String en =
                bridge.sourceHover(
                                context,
                                source,
                                position.line(),
                                position.character(),
                                Locale.ENGLISH,
                                1)
                        .orElseThrow()
                        .markdown();
        String pt =
                bridge.sourceHover(
                                context,
                                source,
                                position.line(),
                                position.character(),
                                Locale.forLanguageTag("pt-BR"),
                                1)
                        .orElseThrow()
                        .markdown();
        assertTrue(en.contains("rgb("), en);
        assertTrue(en.contains("opaque color"), en);
        assertTrue(pt.contains("rgb("), pt);
        assertTrue(pt.contains("cor opaca"), pt);
        assertEquals(
                en,
                bridge.sourceHover(
                                context,
                                source,
                                position.line(),
                                position.character(),
                                Locale.ENGLISH,
                                1)
                        .orElseThrow()
                        .markdown());
    }

    @Test
    void projectDocumentLayoutComesFromTheRegisteredFrontendSpec(@TempDir Path root) {
        final var plain = new CompileOnlyFrontendProvider();
        final var context = new LspProjectContext("fixture", "compile-only", root);
        final var unsupported = new CompilerLanguageServiceBridge(ignored -> plain);
        assertTrue(unsupported.prepareDocumentLayout(context, "fixture", () -> {}).isEmpty());
        assertTrue(
                unsupported
                        .formatEditorDocument(
                                context, "fixture", new Indentation(false, 2), () -> {})
                        .isEmpty());
        final var provider =
                new FrontendProvider() {
                    @Override
                    public FrontendSpec specification() {
                        return FrontendSpec.builder()
                                .languageId("compile-only")
                                .documentLayout(
                                        Optional.of((text, cancelled) ->
                                                new FrontendDocumentLayout.Snapshot() {
                                                    @Override
                                                    public Optional<String> format(
                                                            Indentation indentation,
                                                            Runnable checkCancelled) {
                                                        checkCancelled.run();
                                                        return Optional.of(
                                                                String.valueOf(
                                                                                        indentation
                                                                                                .character())
                                                                                .repeat(
                                                                                        indentation
                                                                                                .charactersPerLevel())
                                                                        + text.stripLeading());
                                                    }

                                                    @Override
                                                    public List<FrontendDocumentLayout.Warning>
                                                            warnings(
                                                                    Indentation indentation,
                                                                    int limit,
                                                                    Runnable checkCancelled) {
                                                        String prefix =
                                                                String.valueOf(
                                                                                indentation
                                                                                        .character())
                                                                        .repeat(
                                                                                indentation
                                                                                        .charactersPerLevel());
                                                        return limit <= 0 || text.startsWith(prefix)
                                                                ? List.of()
                                                                : List.of(
                                                                        new FrontendDocumentLayout
                                                                                .Warning(
                                                                                0,
                                                                                0,
                                                                                1,
                                                                                "fixture.layout",
                                                                                text));
                                                    }

                                                    @Override
                                                    public OptionalInt afterOpening(int offset) {
                                                        return OptionalInt.of(offset + 17);
                                                    }
                                                }))
                                .build();
                    }

                    @Override
                    public FrontendPhaseService compiler() {
                        return plain.compiler();
                    }
                };
        final var bridge = new CompilerLanguageServiceBridge(ignored -> provider);
        final var layout = bridge.prepareDocumentLayout(context, "fixture", () -> {}).orElseThrow();
        assertEquals(22, layout.afterOpening(5).orElseThrow());
        assertEquals(
                "fixture.layout",
                layout.warnings(new Indentation(false, 8), 1, () -> {}).getFirst().code());
        assertEquals(
                "  fixture",
                bridge.formatEditorDocument(context, "fixture", new Indentation(false, 2), () -> {})
                        .orElseThrow());
        assertEquals(
                "        fixture",
                bridge.formatEditorDocument(context, "fixture", new Indentation(false, 8), () -> {})
                        .orElseThrow());
        assertEquals(
                "\tfixture",
                bridge.formatEditorDocument(context, "fixture", new Indentation(true, 8), () -> {})
                        .orElseThrow());
        var description = bridge.describeServer(context);
        assertFalse(description.formattingSupported());
        var protocol = new Lsp4jProtocolMessageMapper();
        assertNull(
                protocol.mapInitializeResult(description)
                        .getCapabilities()
                        .getDocumentFormattingProvider());
        String uri = root.resolve("main.co").toUri().toString();
        assertTrue(bridge.formatDocument(context, uri, "fixture").edits().isEmpty());
        assertTrue(bridge.formatDocument(context, uri, "fixture", 8, false).edits().isEmpty());
    }

    @Test
    void mapsUtf8ToUtf16AcrossMixedLineEndingsAndRejectsSplitSurrogates() {
        final var positions = new DocumentPositionMapper("😀x\r\né\rz\n");
        assertEquals(new DocumentPosition(0, 3), positions.positionOf(5));
        assertEquals(new DocumentPosition(0, 3), positions.positionOf(6));
        assertEquals(new DocumentPosition(1, 0), positions.positionOf(7));
        assertEquals(new DocumentPosition(1, 1), positions.positionOf(9));
        assertEquals(new DocumentPosition(2, 0), positions.positionOf(10));
        assertEquals(new DocumentPosition(3, 0), positions.positionOf(12));
        assertEquals(4, positions.byteOffsetOf(0, 2));
        assertEquals(9, positions.byteOffsetOf(1, 1));
        assertEquals(10, positions.byteOffsetOf(2, 0));
        assertFalse(positions.contains(0, 1));
        assertFalse(positions.contains(0, 4));
        assertFalse(positions.contains(4, 0));
        assertTrue(positions.contains(0, 2));
    }

    @Test
    void sourceReturnShapesReachTheLspMapperWithoutLosingParameters(@TempDir Path temporary)
            throws Exception {
        final var returns =
                List.of(
                        "result<Io>",
                        "result<Io> int",
                        "result<Io> (first: int, second: float)",
                        "optional int");
        for (int i = 0; i < returns.size(); i++) {
            final Path root = Files.createDirectories(temporary.resolve("case" + i)).toRealPath();
            Files.createDirectories(root.resolve("src"));
            Files.writeString(
                    root.resolve("prometeu.json"),
                    """
                    {"name":"app","version":"1.0.0","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[]}
                    """);
            final String output = returns.get(i);
            final String input = output.startsWith("optional") ? "optional int" : "int";
            final String text =
                    "declare error Io { Failed; }\nfn load(left: "
                            + input
                            + ", right: int) -> "
                            + output
                            + " {}\nfn caller() { load(1, 2); }\n";
            final Path file = Files.writeString(root.resolve("src/main.pbs"), text);
            Files.writeString(
                    root.resolve("src/mod.barrel"),
                    "pub error Io; pub fn load(left: "
                            + input
                            + ", right: int) -> "
                            + output
                            + "; pub fn caller() -> void;");
            final String expected = "load(left: " + input + ", right: int) -> " + output;
            final var bridge = new CompilerLanguageServiceBridge();
            final var context = new LspProjectContext("app", "pbs", root);
            final String uri = file.toUri().toString();
            final var mapper = new DocumentPositionMapper(text);
            final var argument = mapper.positionOf(text.indexOf("2);"));
            final var help =
                    bridge.signatureHelp(context, uri, text, argument.line(), argument.character());
            assertEquals(1, help.activeParameter());
            assertEquals(expected, help.signatures().getFirst().label());
            assertEquals(
                    List.of("left: " + input, "right: int"),
                    help.signatures().getFirst().parameters());
            final var protocol = new Lsp4jProtocolMessageMapper().mapSignatureHelp(help);
            assertEquals(1, protocol.getActiveParameter());
            assertEquals(expected, protocol.getSignatures().getFirst().getLabel());
            assertEquals(
                    help.signatures().getFirst().parameters(),
                    protocol.getSignatures().getFirst().getParameters().stream()
                            .map(p -> p.getLabel().getLeft())
                            .toList());
            final var use = mapper.positionOf(text.indexOf("load(1"));
            assertTrue(
                    bridge.hover(context, uri, text, use.line(), use.character())
                            .markdown()
                            .contains(expected));
            assertEquals(
                    expected,
                    bridge
                            .completion(context, uri, text, use.line(), use.character())
                            .items()
                            .stream()
                            .filter(c -> c.label().equals("load"))
                            .findFirst()
                            .orElseThrow()
                            .detail());
            assertEquals(
                    expected.substring("load".length()),
                    bridge.documentSymbols(context, uri, text).symbols().stream()
                            .filter(s -> s.name().equals("load"))
                            .findFirst()
                            .orElseThrow()
                            .detail());
        }
    }

    @Test
    void genericStructsAndFreeFunctionsExposeConcreteSourceSignatures(@TempDir Path root)
            throws Exception {
        Files.createDirectories(root.resolve("src"));
        Files.writeString(
                root.resolve("prometeu.json"),
                """
                {"name":"app","version":"1.0.0","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[]}
                """);
        String text =
                """
                declare struct Box<T>(value: T) { fn get() -> T { return this.value; } }
                fn identity<U>(value: U) -> U { return value; }
                fn demo() -> int { let box = new Box<int>(42); let value = identity<int>(42); return box.get(); }
                """;
        Path file = Files.writeString(root.resolve("src/main.pbs"), text).toRealPath();
        Files.writeString(
                root.resolve("src/mod.barrel"),
                "pub struct Box<T>; pub fn identity<U>(value: U) -> U; pub fn demo() -> int;");
        var bridge = new CompilerLanguageServiceBridge();
        var context = new LspProjectContext("app", "pbs", root.toRealPath());
        var mapper = new DocumentPositionMapper(text);
        var applied = mapper.positionOf(text.indexOf("Box<int>"));
        var hover =
                bridge.hover(
                        context,
                        file.toUri().toString(),
                        text,
                        applied.line(),
                        applied.character());
        assertTrue(hover.markdown().contains("Box<int>"), hover.markdown());
        assertTrue(hover.markdown().contains("get() -> int"), hover.markdown());
        var argument = mapper.positionOf(text.indexOf("identity<int>(42") + 14);
        var help =
                bridge.signatureHelp(
                        context,
                        file.toUri().toString(),
                        text,
                        argument.line(),
                        argument.character());
        assertEquals("identity<int>(value: int) -> int", help.signatures().getFirst().label());
        var parameter = mapper.positionOf(text.indexOf("value: T") + 7);
        var definition =
                bridge.definition(
                        context,
                        file.toUri().toString(),
                        text,
                        parameter.line(),
                        parameter.character());
        assertEquals(text.indexOf("<T>") + 1, definition.locations().getFirst().startCharacter());
    }

    @Test
    void genericContractsKeepSubstitutedSignaturesAcrossTheBridge(@TempDir Path root)
            throws Exception {
        Files.createDirectories(root.resolve("src"));
        Files.writeString(
                root.resolve("prometeu.json"),
                """
                {"name":"app","version":"1.0.0","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[]}
                """);
        String text =
                """
                declare contract Echo<T> { fn echo(value: T) -> T; }
                fn demo(reader: Echo<int>) -> int { return reader.echo(42); }
                """;
        Path file = Files.writeString(root.resolve("src/main.pbs"), text).toRealPath();
        Files.writeString(
                root.resolve("src/mod.barrel"),
                "pub contract Echo<T>; pub fn demo(reader: Echo<int>) -> int;");
        var bridge = new CompilerLanguageServiceBridge();
        var context = new LspProjectContext("app", "pbs", root.toRealPath());
        var mapper = new DocumentPositionMapper(text);
        var applied = mapper.positionOf(text.indexOf("Echo<int>"));
        var hover =
                bridge.hover(
                        context,
                        file.toUri().toString(),
                        text,
                        applied.line(),
                        applied.character());
        assertTrue(hover.markdown().contains("Echo<int>"), hover.markdown());
        assertTrue(hover.markdown().contains("value: int"), hover.markdown());
        var argument = mapper.positionOf(text.indexOf("42)"));
        var help =
                bridge.signatureHelp(
                        context,
                        file.toUri().toString(),
                        text,
                        argument.line(),
                        argument.character());
        assertEquals("echo(value: int) -> int", help.signatures().getFirst().label());
        var parameter = mapper.positionOf(text.indexOf("value: T") + 7);
        var definition =
                bridge.definition(
                        context,
                        file.toUri().toString(),
                        text,
                        parameter.line(),
                        parameter.character());
        assertEquals(text.indexOf("<T>") + 1, definition.locations().getFirst().startCharacter());
    }

    @Test
    void retainedDependencyUsesOriginalSemanticSnapshotAfterDiskChanges(@TempDir Path temporary)
            throws Exception {
        final Path root = temporary.toRealPath();
        final Path library =
                Files.createDirectories(root.resolve(".workspace/repos/lib/src")).getParent();
        Files.createDirectories(root.resolve("src"));
        Files.writeString(
                root.resolve("prometeu.json"),
                """
                {"name":"app","version":"1.0.0","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                 "dependencies":[{"path":".workspace/repos/lib"}]}
                """);
        Files.createDirectories(library.resolve("src/shared"));
        Files.writeString(
                library.resolve("prometeu.json"),
                """
                {"name":"lib","version":"1.0.0","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[]}
                """);
        Files.writeString(root.resolve(".workspace/repos/registry.json"), "{}");
        final String projectText =
                "import { answer } from @lib:shared;\nfn main() -> int { return answer(); }\n";
        final Path projectFile = Files.writeString(root.resolve("src/main.pbs"), projectText);
        final String old =
                "// á 😀\r\nfn answer() -> int { return original(); }\r\nfn original() -> int { return 1; }\r\n";
        final Path libraryFile = Files.writeString(library.resolve("src/shared/main.pbs"), old);
        Files.writeString(library.resolve("src/shared/mod.barrel"), "pub fn answer() -> int;\n");
        final var bridge = new CompilerLanguageServiceBridge();
        final var context = new LspProjectContext("snapshot", "pbs", root);
        try (var registry = new ExternalSourceRegistry()) {
            final String consumer = registry.connect(null, false);
            final String uri =
                    bridge.navigation(
                                    context,
                                    projectFile.toUri().toString(),
                                    projectText,
                                    1,
                                    26,
                                    registry,
                                    consumer)
                            .locations()
                            .getFirst()
                            .uri();
            final var retained = registry.source(consumer, uri);
            assertEquals(old, registry.read(consumer, uri).text());
            Files.writeString(
                    libraryFile,
                    "// different revision\n" + old.replace("original", "replacement"));
            final var target =
                    bridge.navigation(context, uri, null, 1, 28, registry, consumer)
                            .locations()
                            .getFirst();
            assertEquals(2, target.startLine());
            assertEquals(old, registry.read(consumer, target.uri()).text());
            assertTrue(
                    bridge.externalHover(context, uri, 1, 28, registry, consumer)
                            .markdown()
                            .contains("original"));
            assertTrue(retained.context() == registry.source(consumer, uri).context());
            registry.disconnect(consumer);
            registry.connect(consumer, false);
            Assertions.assertThrows(
                    IllegalStateException.class,
                    () ->
                            registry.revalidate(
                                    consumer, uri, path -> bridge.currentSource(context, path)));
            Assertions.assertThrows(
                    IllegalStateException.class, () -> registry.source(consumer, uri));
        }
    }

    @Test
    void externalNavigationRetainsBundledTextAndContinuesIntoHostDeclarations() {
        final Path root = findRepoRoot(Path.of("").toAbsolutePath()).resolve("test-projects/pong");
        final var context = new LspProjectContext("pong", "pbs", root);
        final var bridge = new CompilerLanguageServiceBridge();
        final String source =
                "import { Gfx } from @sdk:gfx;\nfn frame() -> void { Gfx.clear(0); }\n";
        final var position = new DocumentPositionMapper(source).positionOf(source.indexOf("clear"));
        try (var registry = new ExternalSourceRegistry()) {
            final String consumer = registry.connect(null, false);
            final var locations =
                    bridge.navigation(
                                    context,
                                    root.resolve("src/game/court.pbs").toUri().toString(),
                                    source,
                                    position.line(),
                                    position.character(),
                                    registry,
                                    consumer)
                            .locations();
            assertEquals(1, locations.size());
            final String uri = locations.getFirst().uri();
            assertTrue(uri.startsWith("prometeu-source:"));
            final var content = registry.read(consumer, uri);
            assertEquals("bundled", content.descriptor().origin());
            assertTrue(content.descriptor().readOnly());
            assertTrue(content.text().contains("LowGfx.clear"));
            final int call = content.text().indexOf("LowGfx.clear") + "LowGfx.".length();
            final var hostUse = new DocumentPositionMapper(content.text()).positionOf(call);
            assertTrue(
                    bridge.externalHover(
                                    context,
                                    uri,
                                    hostUse.line(),
                                    hostUse.character(),
                                    registry,
                                    consumer)
                            .markdown()
                            .contains("clear"));
            final var host =
                    bridge.navigation(
                                    context,
                                    uri,
                                    null,
                                    hostUse.line(),
                                    hostUse.character(),
                                    registry,
                                    consumer)
                            .locations()
                            .getFirst();
            final var hostContent = registry.read(consumer, host.uri());
            final String[] lines = hostContent.text().split("\n");
            assertTrue(lines[host.startLine()].contains("clear"), lines[host.startLine()]);
            assertFalse(
                    bridge.externalSemanticTokens(context, uri, registry, consumer)
                            .tokens()
                            .isEmpty());
            final var colorUse =
                    new DocumentPositionMapper(content.text())
                            .positionOf(content.text().indexOf("color: Color") + 7);
            final String coreUri =
                    bridge.navigation(
                                    context,
                                    uri,
                                    null,
                                    colorUse.line(),
                                    colorUse.character(),
                                    registry,
                                    consumer)
                            .locations()
                            .getFirst()
                            .uri();
            assertTrue(
                    registry.read(consumer, coreUri)
                            .descriptor()
                            .name()
                            .replace('\\', '/')
                            .contains("core/color"));
        }
    }

    @Test
    void editorialRequestProjectsAndCompilesWithTheProviderFromItsResolver(@TempDir Path root)
            throws IOException {
        Files.writeString(
                root.resolve("prometeu.json"),
                """
                {"name":"app","version":"1.0.0","stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[]}
                """);
        var registry = Files.createDirectories(root.resolve("assets/.prometeu"));
        Files.writeString(
                registry.resolve("index.json"),
                """
                {"assets":[{"asset_id":5,"root":"custom"}]}
                """);
        var asset = Files.createDirectories(root.resolve("assets/custom"));
        Files.writeString(
                asset.resolve("asset.json"),
                """
                {"type":"rom","model":"CustomModel","authoring":{"name":"record"}}
                """);
        var source = Files.createDirectories(root.resolve("src")).resolve("main.pbs");
        var text = "fn probe() -> int { return 1; }";
        Files.writeString(source, text);
        var delegate = FrontendRegistryService.getDefaultProvider();
        var projected = FESurfaceContext.empty();
        var resolutions = new AtomicInteger();
        var projections = new AtomicInteger();
        var compilations = new AtomicInteger();
        var editorial = new AtomicInteger();
        var provider =
                new FrontendProvider() {
                    @Override
                    public FrontendSpec specification() {
                        return delegate.specification();
                    }

                    @Override
                    public FrontendPhaseService compiler() {
                        return (request, diagnostics, logs, issues) -> {
                            compilations.incrementAndGet();
                            assertSame(projected, request.feSurfaceContext());
                            return delegate.compiler().compile(request, diagnostics, logs, issues);
                        };
                    }

                    @Override
                    public FESurfaceContext projectAuthoredRom(
                            Path projectRoot, FESurfaceContext surface) {
                        projections.incrementAndGet();
                        assertEquals("CustomModel", surface.assets().getFirst().romModel());
                        return projected;
                    }

                    @Override
                    public Optional<FrontendLanguageService> languageService() {
                        return Optional.of(
                                new FrontendLanguageService() {
                                    @Override
                                    public boolean completionSupported() {
                                        return true;
                                    }

                                    @Override
                                    public Optional<FrontendEditorialContext>
                                            prepareEditorialContext(
                                                    FrontendPhaseContext context, FileId fileId) {
                                        editorial.incrementAndGet();
                                        assertSame(projected, context.feSurfaceContext());
                                        return Optional.empty();
                                    }
                                });
                    }
                };
        var bridge =
                new CompilerLanguageServiceBridge(language -> {
                    resolutions.incrementAndGet();
                    assertEquals("pbs", language);
                    return provider;
                });

        bridge.completion(
                new LspProjectContext("app", "pbs", root.toRealPath()),
                source.toRealPath().toUri().toString(),
                text,
                0,
                0);

        assertEquals(1, resolutions.get());
        assertEquals(1, projections.get());
        assertEquals(1, compilations.get());
        assertEquals(1, editorial.get());
    }

    @Test
    void offersPublishedBanksKindsAndMembersWhileARouteIsIncomplete(@TempDir Path root)
            throws IOException {
        Files.writeString(
                root.resolve("prometeu.json"),
                """
                {"name":"lab","version":"1","stdlib":"1","language":"pbs","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[]}
                """);
        var registry = Files.createDirectories(root.resolve("assets/.prometeu"));
        Files.writeString(
                registry.resolve("index.json"),
                """
                {"assets":[{"asset_id":1,"root":"audio/storm-eagle"},{"asset_id":2,"root":"hidden","included_in_build":false}]}
                """);
        var bank = Files.createDirectories(root.resolve("assets/audio/storm-eagle"));
        Files.writeString(
                bank.resolve("asset.json"),
                """
                {"type":"sound_bank","artifacts":[{"file":"bank.json"}]}
                """);
        Files.writeString(
                bank.resolve("bank.json"),
                """
                {"samples":[{"sample_id":"a","public_name":"kick"},{"sample_id":"b","public_name":"hi-hat"}]}
                """);
        var src = Files.createDirectories(root.resolve("src"));
        var file =
                Files.writeString(src.resolve("main.pbs"), "fn main() -> int { return 0; }")
                        .toRealPath();
        Files.writeString(src.resolve("mod.barrel"), "pub fn main() -> int;");
        var bridge = new CompilerLanguageServiceBridge();
        var context = new LspProjectContext("lab", "pbs", root.toRealPath());
        var cases =
                Map.of(
                        "@@",
                        List.of("assets"),
                        "@@assets.",
                        List.of("sfx"),
                        "assets.",
                        List.of("sfx"),
                        "@@assets.sfx.audio.st",
                        List.of("storm-eagle"),
                        "@@assets.sfx.audio.storm-eagle/",
                        List.of("sound"),
                        "@@assets.sfx.audio.storm-eagle/sound:",
                        List.of("hi-hat", "kick"),
                        "@@assets.sfx.audio.storm-eagle/sound:hi-",
                        List.of("hi-hat"),
                        "@@assets.sfx.audio.storm-eagle/palette:",
                        List.of());
        for (var entry : cases.entrySet()) {
            String prefix = "fn main() -> int { let caption = \"😀\"; return " + entry.getKey();
            var items =
                    bridge.completion(
                                    context,
                                    file.toUri().toString(),
                                    prefix + "; }",
                                    0,
                                    prefix.length())
                            .items();
            assertEquals(
                    entry.getValue(),
                    items.stream().map(item -> item.label()).toList(),
                    entry.getKey());
        }
        String prefix =
                "fn main() -> int { let caption = \"😀\"; return @@assets.sfx.audio.storm-eagle/sound:";
        var matches =
                bridge.completion(
                                context,
                                file.toUri().toString(),
                                prefix + "ki-old; }",
                                0,
                                prefix.length() + 2)
                        .items();
        var edit = matches.getFirst().textEdit().orElseThrow();
        assertEquals("kick", edit.newText());
        assertEquals(prefix.length(), edit.startCharacter());
        assertEquals(prefix.length() + 6, edit.endCharacter());
    }

    @Test
    void completionProjectsExactPlainTextEditsFromRecoveredPbsAtUtf16Caret(@TempDir Path root)
            throws IOException {
        Files.writeString(
                root.resolve("prometeu.json"),
                """
                {"name":"app","version":"1.0.0","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[]}
                """);
        var src = Files.createDirectories(root.resolve("src"));
        var text =
                """
                import { Pad, Button } from @sdk:input;
                fn main() -> bool { let caption = "😀"; return Pad.draft(Button.Right); } // Pad.d
                """;
        var source = Files.writeString(src.resolve("main.pbs"), text).toRealPath();
        Files.writeString(src.resolve("mod.barrel"), "pub fn main() -> bool;");
        var bridge = new CompilerLanguageServiceBridge();
        var context = new LspProjectContext("app", "pbs", root.toRealPath());
        var protocol = new Lsp4jProtocolMessageMapper();
        var line = text.lines().toList().get(1);
        int start = line.indexOf("draft");
        var candidates =
                protocol.mapCompletion(
                        bridge.completion(context, source.toUri().toString(), text, 1, start + 1));
        assertEquals(
                List.of("down"),
                candidates.getItems().stream().map(item -> item.getLabel()).toList());
        var edit = candidates.getItems().getFirst().getTextEdit().getLeft();
        assertEquals(new Position(1, start), edit.getRange().getStart());
        assertEquals(new Position(1, start + "draft".length()), edit.getRange().getEnd());
        assertEquals("down", edit.getNewText());
        assertTrue(
                bridge.completion(
                                context, source.toUri().toString(), text, 1, line.indexOf("😀") + 1)
                        .items()
                        .isEmpty());
        assertTrue(
                bridge.completion(context, source.toUri().toString(), text, 1, line.length())
                        .items()
                        .isEmpty());
        assertTrue(
                bridge.completion(context, source.toUri().toString(), text, 1, line.length() + 1)
                        .items()
                        .isEmpty());
    }

    @Test
    void editorialEndpointsReturnNeutralResponsesWhenLanguageServiceIsAbsent() {
        final var provider = new CompileOnlyFrontendProvider();
        final CompilerLanguageServiceBridge bridge =
                new CompilerLanguageServiceBridge(languageId -> {
                    if (provider.specification().getLanguageId().equals(languageId)) {
                        return provider;
                    }
                    throw new IllegalArgumentException(
                            "no frontend registered for languageId: " + languageId);
                });
        final LspProjectContext context =
                new LspProjectContext(
                        "main", provider.specification().getLanguageId(), Path.of("."));
        final String documentUri = Path.of("demo.co").toUri().toString();

        final var completion = bridge.completion(context, documentUri, "fn main() {}", 0, 0);
        var description = bridge.describeServer(context);
        assertFalse(description.completionSupported());
        assertTrue(description.completionTriggerCharacters().isEmpty());
        assertFalse(description.signatureHelpSupported());
        assertTrue(description.signatureHelpTriggerCharacters().isEmpty());
        assertTrue(description.signatureHelpRetriggerCharacters().isEmpty());
        var protocol = new Lsp4jProtocolMessageMapper();
        var capabilities = protocol.mapInitializeResult(description).getCapabilities();
        assertNull(capabilities.getCompletionProvider());
        assertNull(capabilities.getSignatureHelpProvider());
        assertFalse(completion.incomplete());
        assertTrue(completion.items().isEmpty());

        final var hover = bridge.hover(context, documentUri, "fn main() {}", 0, 0);
        assertEquals("No symbol information.", hover.markdown());

        final var signatureHelp = bridge.signatureHelp(context, documentUri, "fn main() {}", 0, 0);
        assertTrue(signatureHelp.signatures().isEmpty());
        assertEquals(0, signatureHelp.activeSignature());
        assertEquals(0, signatureHelp.activeParameter());

        final var definition = bridge.definition(context, documentUri, "fn main() {}", 0, 0);
        assertTrue(definition.locations().isEmpty());

        final var references = bridge.references(context, documentUri, "fn main() {}", 0, 0, true);
        assertTrue(references.locations().isEmpty());

        final var documentSymbols = bridge.documentSymbols(context, documentUri, "fn main() {}");
        assertTrue(documentSymbols.symbols().isEmpty());

        final var workspaceSymbols = bridge.workspaceSymbols(context, "frame");
        assertTrue(workspaceSymbols.symbols().isEmpty());

        final var prepareRename = bridge.prepareRename(context, documentUri, "fn main() {}", 0, 0);
        assertFalse(prepareRename.renameable());
        final var rename = bridge.rename(context, documentUri, "fn main() {}", 0, 0, "other");
        assertFalse(rename.applied());
        assertTrue(rename.edits().isEmpty());

        final var semanticTokens = bridge.semanticTokens(context, documentUri, "fn main() {}");
        assertTrue(semanticTokens.legend().isEmpty());
        assertTrue(semanticTokens.tokens().isEmpty());

        assertTrue(
                bridge.codeActions(
                                context,
                                documentUri,
                                "fn main() {}",
                                List.of(
                                        new BaselineCodeActionDiagnostic(
                                                "E_SEM_DUPLICATE_RESERVED_ATTRIBUTE", 0, 0, 0, 1)))
                        .actions()
                        .isEmpty());
        assertTrue(bridge.documentLinks(context, documentUri, "fn main() {}").links().isEmpty());
        assertTrue(bridge.formatDocument(context, documentUri, "fn main() {}").edits().isEmpty());
        assertTrue(bridge.foldingRanges(context, documentUri, "fn main() {}").ranges().isEmpty());
        assertTrue(
                bridge.selectionRanges(
                                context,
                                documentUri,
                                "fn main() {}",
                                List.of(new DocumentPosition(0, 0)))
                        .ranges()
                        .isEmpty());
    }

    @Test
    void malformedForInsideStructProducesEditorDiagnostic(@TempDir Path root) throws IOException {
        Files.writeString(
                root.resolve("prometeu.json"),
                """
                {"name":"lab","version":"1","stdlib":"1","language":"pbs","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[]}
                """);
        var src = Files.createDirectories(root.resolve("src"));
        var text =
                """
                declare struct Enemy() {
                    fn tick() {
                        for i: int from 0 : 4 {
                            let x = i;
                        }
                    }
                }
                """;
        var file = Files.writeString(src.resolve("main.pbs"), text).toRealPath();
        Files.writeString(src.resolve("mod.barrel"), "pub struct Enemy;");
        var analysis =
                new CompilerLanguageServiceBridge()
                        .analyzeDocument(
                                new LspProjectContext("lab", "pbs", root.toRealPath()),
                                file.toUri().toString(),
                                text);
        assertTrue(
                analysis.issues().stream()
                        .anyMatch(issue ->
                                issue.code().equals("E_PARSE_INVALID_FOR_FORM")
                                        && issue.message().contains("end is exclusive")
                                        && issue.startLine() == 2),
                analysis.issues()::toString);
        var editor =
                new CompilerLanguageServiceBridge()
                        .viewerProjectSource(
                                new LspProjectContext("lab", "pbs", root.toRealPath()), file, text)
                        .orElseThrow();
        assertTrue(
                editor.issues().stream()
                        .anyMatch(issue ->
                                issue.code().equals("E_PARSE_INVALID_FOR_FORM")
                                        && issue.startLine() == 2),
                editor.issues()::toString);
    }

    @Test
    void analyzeDocumentReturnsCompilerDiagnosticsForOverlayContent() {
        final Path projectRoot =
                findRepoRoot(Path.of("").toAbsolutePath().normalize())
                        .resolve("test-projects")
                        .resolve("pong")
                        .toAbsolutePath()
                        .normalize();
        final Path documentPath = projectRoot.resolve("src/game/court.pbs");
        final String invalidOverlay =
                """
                fn frame() -> void {
                  let broken: int = ;
                }
                """;
        final CompilerLanguageServiceBridge bridge = new CompilerLanguageServiceBridge();

        final var analysis =
                bridge.analyzeDocument(
                        new LspProjectContext("pong", "pbs", projectRoot),
                        documentPath.toUri().toString(),
                        invalidOverlay);

        assertFalse(
                analysis.issues().isEmpty(), "analyzeDocument must surface compiler diagnostics");
        assertTrue(
                analysis.issues().stream()
                        .anyMatch(issue -> issue.severity() == BaselineIssueSeverity.ERROR));
        assertTrue(analysis.issues().stream().anyMatch(issue -> issue.startLine() == 1));
        assertTrue(
                analysis.issues().stream()
                        .noneMatch(issue -> issue.message().contains("Compiler-backed baseline")));
        assertTrue(analysis.issues().stream().allMatch(issue -> issue.source().equals("pbs")));
        assertTrue(
                analysis.issues().stream().noneMatch(issue -> issue.source().equals(issue.code())));
        assertTrue(analysis.issues().stream().anyMatch(issue -> !issue.code().isBlank()));
    }

    @Test
    void semanticTokensReturnsPbsLegendAndTokens() {
        final CompilerLanguageServiceBridge bridge = new CompilerLanguageServiceBridge();
        final var semanticTokens =
                bridge.semanticTokens(
                        new LspProjectContext("main", "pbs", Path.of(".")),
                        Path.of("demo.pbs").toUri().toString(),
                        """
                        struct Vec2 {
                          fn length() -> int {
                            return 0;
                          }
                        }

                        service Log {}
                        host Input {}
                        enum ResultKind { Ok = 1; }

                        fn main() -> void {
                          const answer: int = 42;
                          let value = new Vec2();
                          value.length();
                          Log.info();
                          Input.read();
                          let kind: ResultKind;
                        }
                        """);

        assertTrue(semanticTokens.legend().contains("pbs-keyword"));
        assertTrue(
                semanticTokens.tokens().stream()
                        .anyMatch(token -> token.semanticKey().equals("pbs-keyword")));
        assertTrue(
                semanticTokens.tokens().stream()
                        .anyMatch(token -> token.semanticKey().equals("pbs-number")));
        assertTrue(
                semanticTokens.tokens().stream()
                        .anyMatch(token -> token.semanticKey().equals("pbs-struct")));
        assertTrue(
                semanticTokens.tokens().stream()
                        .anyMatch(token -> token.semanticKey().equals("pbs-function")));
        assertTrue(
                semanticTokens.tokens().stream()
                        .anyMatch(token -> token.semanticKey().equals("pbs-method")));
        assertTrue(
                semanticTokens.tokens().stream()
                        .anyMatch(token -> token.semanticKey().equals("pbs-const")));
        assertTrue(
                semanticTokens.tokens().stream()
                        .anyMatch(token -> token.semanticKey().equals("pbs-builtin-type")));
        assertTrue(
                semanticTokens.tokens().stream()
                        .anyMatch(token -> token.semanticKey().equals("pbs-constructor")));
        assertTrue(
                semanticTokens.tokens().stream()
                        .anyMatch(token -> token.semanticKey().equals("pbs-service")));
        assertTrue(
                semanticTokens.tokens().stream()
                        .anyMatch(token -> token.semanticKey().equals("pbs-host")));
        assertTrue(
                semanticTokens.tokens().stream()
                        .anyMatch(token -> token.semanticKey().equals("pbs-enum")));
    }

    @Test
    void semanticTokensClassifyBuiltinTypesExposedByImportedStdlibModules() {
        final CompilerLanguageServiceBridge bridge = new CompilerLanguageServiceBridge();

        final var semanticTokens =
                bridge.semanticTokens(
                        new LspProjectContext("main", "pbs", Path.of(".")),
                        Path.of("demo.pbs").toUri().toString(),
                        """
                        import { Pad, Button, Touch } from @sdk:input;

                        fn main() -> void {
                          let touch : long = Touch.x();
                        }
                        """);

        assertTrue(
                semanticTokens.tokens().stream()
                        .anyMatch(token -> token.semanticKey().equals("pbs-builtin-type")));
    }

    @Test
    void semanticTokenOverlayReplacesAResolvedUseAndKeepsBrokenText(@TempDir final Path tempDir)
            throws IOException {
        final Path projectRoot = tempDir.resolve("app");
        final Path source = projectRoot.resolve("src").resolve("main.pbs");
        Files.createDirectories(source.getParent());
        Files.writeString(
                projectRoot.resolve("prometeu.json"),
                """
                {
                  "name": "app",
                  "version": "1.0.0",
                  "language": "pbs",
                  "stdlib": "1",
                  "target": "Game",
                  "manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies": []
                }
                """);
        final String text =
                """
                fn helper() -> int {
                  return 1;
                }

                fn main() -> int {
                  return helper;
                }
                """;
        Files.writeString(source, text);
        Files.writeString(
                source.getParent().resolve("mod.barrel"),
                """
                pub fn helper() -> int;
                pub fn main() -> int;
                """);
        final CompilerLanguageServiceBridge bridge = new CompilerLanguageServiceBridge();
        final Path realSource = source.toRealPath();
        final var tokens =
                bridge.semanticTokens(
                        new LspProjectContext("app", "pbs", projectRoot.toRealPath()),
                        realSource.toUri().toString(),
                        text);
        final int helperUse = text.indexOf("return helper") + "return ".length();
        assertTrue(
                tokens.tokens().stream()
                        .anyMatch(token ->
                                token.semanticKey().equals("pbs-function")
                                        && token.line()
                                                == new DocumentPositionMapper(text)
                                                        .positionOf(helperUse)
                                                        .line()
                                        && token.startCharacter()
                                                == new DocumentPositionMapper(text)
                                                        .positionOf(helperUse)
                                                        .character()));

        final String broken = "fn main( {";
        final var brokenTokens =
                bridge.semanticTokens(
                        new LspProjectContext("app", "pbs", projectRoot.toRealPath()),
                        realSource.toUri().toString(),
                        broken);
        assertTrue(
                brokenTokens.tokens().stream()
                        .anyMatch(token -> token.semanticKey().equals("pbs-keyword")));
        assertTrue(
                brokenTokens.tokens().stream()
                        .anyMatch(token -> token.semanticKey().equals("pbs-punctuation")));
    }

    @Test
    void callHierarchyUsesAstCallsAndRefusesAStruct(@TempDir final Path tempDir)
            throws IOException {
        final Path projectRoot = tempDir.resolve("app");
        final Path source = projectRoot.resolve("src").resolve("main.pbs");
        Files.createDirectories(source.getParent());
        Files.writeString(
                projectRoot.resolve("prometeu.json"),
                """
                {
                  "name": "app",
                  "version": "1.0.0",
                  "language": "pbs",
                  "stdlib": "1",
                  "target": "Game",
                  "manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies": []
                }
                """);
        final String text =
                """
                fn helper() -> int {
                  return 1;
                }

                fn main() -> int {
                  return helper();
                }
                """;
        Files.writeString(source, text);
        Files.writeString(
                source.getParent().resolve("mod.barrel"),
                """
                pub fn helper() -> int;
                pub fn main() -> int;
                """);
        final CompilerLanguageServiceBridge bridge = new CompilerLanguageServiceBridge();
        final LspProjectContext context =
                new LspProjectContext("app", "pbs", projectRoot.toRealPath());
        final String uri = source.toRealPath().toUri().toString();
        final DocumentPositionMapper mapper = new DocumentPositionMapper(text);
        final var mainPosition = mapper.positionOf(text.indexOf("fn main") + 1);
        final var prepared =
                bridge.prepareCallHierarchy(
                        context, uri, text, mainPosition.line(), mainPosition.character());
        assertEquals(1, prepared.size());
        assertEquals("main", prepared.getFirst().name());
        final var outgoing = bridge.outgoingCalls(context, uri, text, prepared.getFirst());
        assertTrue(outgoing.stream().anyMatch(call -> call.item().name().equals("helper")));
        final var structPosition = mapper.positionOf(text.indexOf("fn helper") + 1);
        final var helper =
                bridge.prepareCallHierarchy(
                        context, uri, text, structPosition.line(), structPosition.character());
        assertEquals("helper", helper.getFirst().name());
        assertTrue(
                bridge.incomingCalls(context, uri, text, helper.getFirst()).stream()
                        .anyMatch(call -> call.item().name().equals("main")));
    }

    @Test
    void completionHoverAndSignatureHelpUseCompilerBackedEditorialResolution() {
        final Path projectRoot =
                findRepoRoot(Path.of("").toAbsolutePath().normalize())
                        .resolve("test-projects")
                        .resolve("pong")
                        .toAbsolutePath()
                        .normalize();
        final Path documentPath = projectRoot.resolve("src/game/court.pbs");
        final String overlay =
                """
                declare struct Vec() {
                  fn blend(dx: int, dy: int) -> int { return dx; }
                }

                fn mix(left: int, right: int) -> int { return left; }

                fn frame(vec: Vec) -> void {
                  mix(1, 2);
                  vec.blend(1, 2);
                  new Vec();
                }
                """;
        final CompilerLanguageServiceBridge bridge = new CompilerLanguageServiceBridge();
        final LspProjectContext context = new LspProjectContext("pong", "pbs", projectRoot);
        final DocumentPositionMapper mapper = new DocumentPositionMapper(overlay);
        final var completionPosition = mapper.positionOf(overlay.indexOf("mix(1, 2);"));
        final var hoverPosition = mapper.positionOf(overlay.indexOf("blend(1, 2);"));
        final var functionSignaturePosition = mapper.positionOf(overlay.indexOf("2);"));
        final var constructorSignaturePosition = mapper.positionOf(overlay.indexOf("Vec();") + 4);

        final var completion =
                bridge.completion(
                        context,
                        documentPath.toUri().toString(),
                        overlay,
                        completionPosition.line(),
                        completionPosition.character());
        assertTrue(completion.items().stream().anyMatch(item -> item.label().equals("mix")));
        assertTrue(completion.items().stream().anyMatch(item -> item.label().equals("vec")));

        final var hover =
                bridge.hover(
                        context,
                        documentPath.toUri().toString(),
                        overlay,
                        hoverPosition.line(),
                        hoverPosition.character());
        assertTrue(hover.markdown().contains("blend(dx: int, dy: int) -> int"));
        assertTrue(hover.markdown().contains("**method**"));
        assertFalse(hover.markdown().contains("arg0"));

        final var functionSignatureHelp =
                bridge.signatureHelp(
                        context,
                        documentPath.toUri().toString(),
                        overlay,
                        functionSignaturePosition.line(),
                        functionSignaturePosition.character());
        assertEquals(1, functionSignatureHelp.activeParameter());
        assertEquals(
                "mix(left: int, right: int) -> int",
                functionSignatureHelp.signatures().getFirst().label());

        final var constructorSignatureHelp =
                bridge.signatureHelp(
                        context,
                        documentPath.toUri().toString(),
                        overlay,
                        constructorSignaturePosition.line(),
                        constructorSignaturePosition.character());
        assertEquals("Vec()", constructorSignatureHelp.signatures().getFirst().label());
    }

    @Test
    void completionHoverAndSignatureHelpUseStdlibSemanticParameterNames() {
        final Path projectRoot =
                findRepoRoot(Path.of("").toAbsolutePath().normalize())
                        .resolve("test-projects")
                        .resolve("pong")
                        .toAbsolutePath()
                        .normalize();
        final Path documentPath = projectRoot.resolve("src/game/court.pbs");
        final String overlay =
                """
                import { Gfx } from @sdk:gfx;

                fn frame() -> void {
                  Gfx.clear(5);
                }
                """;
        final CompilerLanguageServiceBridge bridge = new CompilerLanguageServiceBridge();
        final LspProjectContext context = new LspProjectContext("pong", "pbs", projectRoot);
        final DocumentPositionMapper mapper = new DocumentPositionMapper(overlay);
        final var memberPosition = mapper.positionOf(overlay.indexOf("clear"));
        final var signaturePosition = mapper.positionOf(overlay.indexOf("5);"));

        final var completion =
                bridge.completion(
                        context,
                        documentPath.toUri().toString(),
                        overlay,
                        memberPosition.line(),
                        memberPosition.character());
        final var clear565Completion =
                completion.items().stream()
                        .filter(item -> item.label().equals("clear"))
                        .findFirst()
                        .orElseThrow();
        assertTrue(clear565Completion.detail().contains("clear(color:"));
        assertTrue(clear565Completion.documentation().contains("Clears the render target."));
        assertTrue(clear565Completion.documentation().contains("- `color`: fill color."));
        assertFalse(clear565Completion.detail().contains("arg0"));

        final var hover =
                bridge.hover(
                        context,
                        documentPath.toUri().toString(),
                        overlay,
                        memberPosition.line(),
                        memberPosition.character());
        assertTrue(hover.markdown().contains("clear(color:"));
        assertTrue(hover.markdown().contains("Clears the render target."));
        assertTrue(hover.markdown().contains("- `color`: fill color."));
        assertFalse(hover.markdown().contains("arg0"));

        final var signatureHelp =
                bridge.signatureHelp(
                        context,
                        documentPath.toUri().toString(),
                        overlay,
                        signaturePosition.line(),
                        signaturePosition.character());
        assertTrue(signatureHelp.signatures().getFirst().label().contains("clear(color:"));
        assertTrue(
                signatureHelp.signatures().getFirst().parameters().getFirst().startsWith("color:"));
        assertFalse(signatureHelp.signatures().getFirst().label().contains("arg0"));
    }

    @Test
    void hoverAndCompletionExposeCompilerResolvedDocMarkdown() {
        final Path projectRoot =
                findRepoRoot(Path.of("").toAbsolutePath().normalize())
                        .resolve("test-projects")
                        .resolve("pong")
                        .toAbsolutePath()
                        .normalize();
        final Path documentPath = projectRoot.resolve("src/game/court.pbs");
        final String overlay =
                """
                [Doc(markdown = \"""
                Computes the answer.

                - returns `42`
                - has no parameters
                \""")]
                fn helper() -> int { return 42; }

                fn frame() -> void {
                  helper();
                }
                """;
        final CompilerLanguageServiceBridge bridge = new CompilerLanguageServiceBridge();
        final LspProjectContext context = new LspProjectContext("pong", "pbs", projectRoot);
        final DocumentPositionMapper mapper = new DocumentPositionMapper(overlay);
        final var helperPosition = mapper.positionOf(overlay.indexOf("helper();"));

        final var hover =
                bridge.hover(
                        context,
                        documentPath.toUri().toString(),
                        overlay,
                        helperPosition.line(),
                        helperPosition.character());
        assertTrue(hover.markdown().contains("Computes the answer."));
        assertTrue(hover.markdown().contains("- returns `42`"));
        assertTrue(
                hover.markdown().indexOf("**function**")
                        < hover.markdown().indexOf("Computes the answer."));

        final var completion =
                bridge.completion(
                        context,
                        documentPath.toUri().toString(),
                        overlay,
                        helperPosition.line(),
                        helperPosition.character());
        final var helper =
                completion.items().stream()
                        .filter(item -> item.label().equals("helper"))
                        .findFirst()
                        .orElseThrow();
        assertTrue(helper.documentation().contains("Computes the answer."));
        assertTrue(helper.documentation().contains("- returns `42`"));
    }

    @Test
    void definitionUsesEditorialLookupAndPhysicalStdlibFiles() {
        final Path projectRoot =
                findRepoRoot(Path.of("").toAbsolutePath().normalize())
                        .resolve("test-projects")
                        .resolve("pong")
                        .toAbsolutePath()
                        .normalize();
        final Path documentPath = projectRoot.resolve("src/game/court.pbs");
        final String overlay =
                """
                import { Gfx } from @sdk:gfx;

                declare struct Vec() {
                  fn blend(dx: int, dy: int) -> int { return dx; }
                }

                fn helper() -> int { return 42; }

                fn frame(vec: Vec) -> void {
                  helper();
                  vec.blend(1, 2);
                  Gfx.clear(5);
                  let n: int = 1;
                  n;
                }
                """;
        final CompilerLanguageServiceBridge bridge = new CompilerLanguageServiceBridge();
        final LspProjectContext context = new LspProjectContext("pong", "pbs", projectRoot);
        final DocumentPositionMapper mapper = new DocumentPositionMapper(overlay);

        final var helperUse = mapper.positionOf(overlay.indexOf("helper();"));
        final var helperDefinition =
                bridge.definition(
                        context,
                        documentPath.toUri().toString(),
                        overlay,
                        helperUse.line(),
                        helperUse.character());
        assertEquals(1, helperDefinition.locations().size());
        assertEquals(
                documentPath.toUri().toString(), helperDefinition.locations().getFirst().uri());
        assertTrue(helperDefinition.locations().getFirst().startLine() < helperUse.line());

        final var blendUse = mapper.positionOf(overlay.indexOf("blend(1"));
        final var blendDefinition =
                bridge.definition(
                        context,
                        documentPath.toUri().toString(),
                        overlay,
                        blendUse.line(),
                        blendUse.character());
        assertEquals(1, blendDefinition.locations().size());
        assertEquals(documentPath.toUri().toString(), blendDefinition.locations().getFirst().uri());

        final var clearUse = mapper.positionOf(overlay.indexOf("clear"));
        final var clearHover =
                bridge.hover(
                        context,
                        documentPath.toUri().toString(),
                        overlay,
                        clearUse.line(),
                        clearUse.character());
        assertTrue(clearHover.markdown().contains("clear(color:"));
        final var clearDefinition =
                bridge.definition(
                        context,
                        documentPath.toUri().toString(),
                        overlay,
                        clearUse.line(),
                        clearUse.character());
        assertTrue(
                clearDefinition.locations().isEmpty(),
                "stdlib is loaded from a virtual path, so definition stays empty until a physical file exists");

        final var builtinUse = mapper.positionOf(overlay.indexOf("int = 1"));
        final var builtinHover =
                bridge.hover(
                        context,
                        documentPath.toUri().toString(),
                        overlay,
                        builtinUse.line(),
                        builtinUse.character());
        assertTrue(builtinHover.markdown().contains("builtin"));
        final var builtinDefinition =
                bridge.definition(
                        context,
                        documentPath.toUri().toString(),
                        overlay,
                        builtinUse.line(),
                        builtinUse.character());
        assertTrue(builtinDefinition.locations().isEmpty());
    }

    @Test
    void referencesUsesDefinitionIdentityOnPhysicalFilesAndHonorsIncludeDeclaration() {
        final Path projectRoot =
                findRepoRoot(Path.of("").toAbsolutePath().normalize())
                        .resolve("test-projects")
                        .resolve("pong")
                        .toAbsolutePath()
                        .normalize();
        final Path documentPath = projectRoot.resolve("src/game/court.pbs");
        final String overlay =
                """
                import { Gfx } from @sdk:gfx;

                declare struct Vec() {
                  fn blend(dx: int, dy: int) -> int { return dx; }
                }

                fn helper() -> int { return 42; }

                fn frame(vec: Vec) -> void {
                  helper();
                  helper();
                  vec.blend(1, 2);
                  Gfx.clear(5);
                  let n: int = 1;
                  n;
                  // helper
                  let text = "helper";
                }
                """;
        final CompilerLanguageServiceBridge bridge = new CompilerLanguageServiceBridge();
        final LspProjectContext context = new LspProjectContext("pong", "pbs", projectRoot);
        final DocumentPositionMapper mapper = new DocumentPositionMapper(overlay);
        final String documentUri = documentPath.toUri().toString();

        final var helperUse = mapper.positionOf(overlay.indexOf("helper();"));
        final var helperUsages =
                bridge.references(
                        context,
                        documentUri,
                        overlay,
                        helperUse.line(),
                        helperUse.character(),
                        false);
        assertEquals(3, helperUsages.locations().size(), helperUsages.locations().toString());
        assertTrue(
                helperUsages.locations().stream()
                        .allMatch(location -> location.uri().equals(documentUri)));

        final var helperWithDeclaration =
                bridge.references(
                        context,
                        documentUri,
                        overlay,
                        helperUse.line(),
                        helperUse.character(),
                        true);
        assertTrue(helperWithDeclaration.locations().size() > helperUsages.locations().size());

        final var clearUse = mapper.positionOf(overlay.indexOf("clear"));
        final var clearReferences =
                bridge.references(
                        context, documentUri, overlay, clearUse.line(), clearUse.character(), true);
        assertTrue(clearReferences.locations().isEmpty());

        final var builtinUse = mapper.positionOf(overlay.indexOf("int = 1"));
        final var builtinReferences =
                bridge.references(
                        context,
                        documentUri,
                        overlay,
                        builtinUse.line(),
                        builtinUse.character(),
                        true);
        assertTrue(builtinReferences.locations().isEmpty());
    }

    @Test
    void renameRewritesPhysicalFunctionSitesAndRefusesStdlib() {
        final Path projectRoot =
                findRepoRoot(Path.of("").toAbsolutePath().normalize())
                        .resolve("test-projects")
                        .resolve("pong")
                        .toAbsolutePath()
                        .normalize();
        final Path documentPath = projectRoot.resolve("src/game/court.pbs");
        final String overlay =
                """
                import { Gfx } from @sdk:gfx;

                fn helper() -> int { return 42; }

                fn frame() -> void {
                  helper();
                  helper();
                  Gfx.clear(5);
                  let n: int = 1;
                  // helper
                  let text = "helper";
                }
                """;
        final CompilerLanguageServiceBridge bridge = new CompilerLanguageServiceBridge();
        final LspProjectContext context = new LspProjectContext("pong", "pbs", projectRoot);
        final DocumentPositionMapper mapper = new DocumentPositionMapper(overlay);
        final String documentUri = documentPath.toUri().toString();

        final var helperUse = mapper.positionOf(overlay.indexOf("helper();"));
        final var prepared =
                bridge.prepareRename(
                        context, documentUri, overlay, helperUse.line(), helperUse.character());
        assertTrue(prepared.renameable(), prepared.toString());

        final var renamed =
                bridge.rename(
                        context,
                        documentUri,
                        overlay,
                        helperUse.line(),
                        helperUse.character(),
                        "aid");
        assertTrue(renamed.applied(), renamed.message());
        assertEquals(3, renamed.edits().size(), renamed.edits().toString());
        assertTrue(renamed.edits().stream().allMatch(edit -> edit.newText().equals("aid")));
        assertTrue(renamed.edits().stream().allMatch(edit -> edit.uri().equals(documentUri)));

        final var clearUse = mapper.positionOf(overlay.indexOf("clear"));
        final var stdlibPrepared =
                bridge.prepareRename(
                        context, documentUri, overlay, clearUse.line(), clearUse.character());
        assertFalse(stdlibPrepared.renameable());
        final var stdlibRename =
                bridge.rename(
                        context,
                        documentUri,
                        overlay,
                        clearUse.line(),
                        clearUse.character(),
                        "wipe");
        assertFalse(stdlibRename.applied());
        assertTrue(stdlibRename.edits().isEmpty());
        final var interfaceBarrel =
                bridge.withOverlays(Map.of(documentPath, overlay))
                        .currentSource(context, Path.of("/virtual/stdlib/sdk/gfx/mod.barrel"))
                        .orElseThrow();
        assertTrue(interfaceBarrel.readOnly());
        assertEquals("bundled", interfaceBarrel.origin());
    }

    @Test
    void editorRenameTrialRefusesAProposalThatLeavesAnExportUnresolved(@TempDir Path root)
            throws IOException {
        final var canonicalRoot = root.toRealPath();
        Files.writeString(
                canonicalRoot.resolve("prometeu.json"),
                """
                {"name":"app","version":"1.0.0","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[]}
                """);
        final var src = Files.createDirectories(canonicalRoot.resolve("src"));
        final var text = "fn helper() -> int { return 1; }\n[Frame] fn frame() -> void {}\n";
        final var barrelText = "pub fn helper() -> int;\npub fn frame() -> void;\n";
        final var source = Files.writeString(src.resolve("main.pbs"), text);
        final var barrel = Files.writeString(src.resolve("mod.barrel"), barrelText);
        final var context = new LspProjectContext("app", "pbs", canonicalRoot);
        final var bridge = new CompilerLanguageServiceBridge();
        final var changed = text.replace("helper", "renamed");
        assertFalse(bridge.editorRenameResultValid(context, Map.of(source, changed), () -> {}));
        assertTrue(
                bridge.editorRenameResultValid(
                        context,
                        Map.of(source, changed, barrel, barrelText.replace("helper", "renamed")),
                        () -> {}));
        assertEquals(text, Files.readString(source));
        assertEquals(barrelText, Files.readString(barrel));
    }

    @Test
    void renameRefusesTheCompleteResultWhenASecondTargetCannotBeMapped(@TempDir Path root)
            throws IOException {
        Files.writeString(
                root.resolve("prometeu.json"),
                """
                {"name":"app","version":"1.0.0","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[]}
                """);
        final var src = Files.createDirectories(root.resolve("src"));
        final var program = "fn frame() -> void {}\n";
        final var source = Files.writeString(src.resolve("main.pbs"), program).toRealPath();
        Files.writeString(src.resolve("mod.barrel"), "pub fn frame() -> void;\n");
        final var context = new LspProjectContext("app", "pbs", root.toRealPath());
        final var delegate = FrontendRegistryService.require("pbs");
        final var language = delegate.languageService().orElseThrow();

        for (final var second :
                List.of(
                        new FrontendRenameEdit(src.resolve("missing.pbs"), 3, 8, "tick"),
                        new FrontendRenameEdit(source, 3, 999, "tick"))) {
            final var provider =
                    new FrontendProvider() {
                        @Override
                        public FrontendSpec specification() {
                            return delegate.specification();
                        }

                        @Override
                        public FrontendPhaseService compiler() {
                            return delegate.compiler();
                        }

                        @Override
                        public Optional<FrontendLanguageService> languageService() {
                            return Optional.of(
                                    new FrontendLanguageService() {
                                        @Override
                                        public Optional<FrontendEditorialContext>
                                                prepareEditorialContext(
                                                        FrontendPhaseContext phase, FileId file) {
                                            return language.prepareEditorialContext(phase, file);
                                        }

                                        @Override
                                        public FrontendRenameResult rename(
                                                FrontendDocumentRequest request,
                                                FrontendEditorialContext editorial,
                                                int offset,
                                                String newName) {
                                            return FrontendRenameResult.applied(
                                                    List.of(
                                                            new FrontendRenameEdit(
                                                                    source, 3, 8, "tick"),
                                                            second));
                                        }
                                    });
                        }
                    };
            final var result =
                    new CompilerLanguageServiceBridge(ignored -> provider)
                            .rename(context, source.toUri().toString(), program, 0, 3, "tick");
            assertFalse(result.applied(), result::toString);
            assertTrue(result.edits().isEmpty());
        }
    }

    @Test
    void quickFixDeletesTheDuplicateDocDiagnosticAndIgnoresOtherCodes() throws IOException {
        final Path projectRoot =
                findRepoRoot(Path.of("").toAbsolutePath().normalize())
                        .resolve("test-projects")
                        .resolve("pong")
                        .toAbsolutePath()
                        .normalize();
        final Path documentPath = projectRoot.resolve("src/game/court.pbs");
        final String overlay =
                Files.readString(documentPath)
                        + """
                        [Doc(markdown = \"""
                        First.
                        \""")]
                        [Doc(markdown = \"""
                        Second.
                        \""")]
                        fn duplicated() -> void { return; }

                        fn frame() -> void { return; }
                        """;
        final CompilerLanguageServiceBridge bridge = new CompilerLanguageServiceBridge();
        final LspProjectContext context = new LspProjectContext("pong", "pbs", projectRoot);
        final String documentUri = documentPath.toUri().toString();

        final var analysis = bridge.analyzeDocument(context, documentUri, overlay);
        final var duplicates =
                analysis.issues().stream()
                        .filter(issue -> issue.code().equals("E_SEM_DUPLICATE_RESERVED_ATTRIBUTE"))
                        .toList();
        assertEquals(1, duplicates.size(), analysis.issues().toString());
        final var duplicate = duplicates.getFirst();
        assertFalse(duplicate.code().isBlank());
        final var diagnostic =
                new BaselineCodeActionDiagnostic(
                        duplicate.code(),
                        duplicate.startLine(),
                        duplicate.startCharacter(),
                        duplicate.endLine(),
                        duplicate.endCharacter());

        final var actions = bridge.codeActions(context, documentUri, overlay, List.of(diagnostic));
        assertEquals(1, actions.actions().size(), actions.toString());
        final var action = actions.actions().getFirst();
        assertEquals("Remove duplicate reserved attribute", action.title());
        assertEquals(documentUri, action.uri());
        assertEquals("", action.newText());
        assertEquals(diagnostic.startLine(), action.startLine());
        assertEquals(diagnostic.startCharacter(), action.startCharacter());
        assertEquals(diagnostic.endLine(), action.endLine());
        assertEquals(diagnostic.endCharacter(), action.endCharacter());
        final String removed =
                sourceSlice(
                        overlay,
                        action.startLine(),
                        action.startCharacter(),
                        action.endLine(),
                        action.endCharacter());
        assertTrue(removed.contains("Second."), removed);
        assertFalse(removed.contains("First."), removed);

        final var wrongCode =
                new BaselineCodeActionDiagnostic(
                        "E_SEM_MALFORMED_RESERVED_ATTRIBUTE",
                        diagnostic.startLine(),
                        diagnostic.startCharacter(),
                        diagnostic.endLine(),
                        diagnostic.endCharacter());
        assertTrue(
                bridge.codeActions(context, documentUri, overlay, List.of(wrongCode))
                        .actions()
                        .isEmpty());
        assertTrue(
                bridge.codeActions(context, documentUri, overlay, List.of()).actions().isEmpty());

        final String malformed =
                Files.readString(documentPath)
                        + """
                        [Doc(text = \"""
                        Wrong argument.
                        \""")]
                        fn frame() -> void { return; }
                        """;
        final var malformedAnalysis = bridge.analyzeDocument(context, documentUri, malformed);
        final var malformedDiagnostics =
                malformedAnalysis.issues().stream()
                        .map(issue ->
                                new BaselineCodeActionDiagnostic(
                                        issue.code(),
                                        issue.startLine(),
                                        issue.startCharacter(),
                                        issue.endLine(),
                                        issue.endCharacter()))
                        .toList();
        assertTrue(
                bridge.codeActions(context, documentUri, malformed, malformedDiagnostics)
                        .actions()
                        .isEmpty());
    }

    @Test
    void codeActionProjectionKeepsExactInsertionsAndRejectsClampedByteRanges(@TempDir Path root)
            throws IOException {
        final var canonicalRoot = root.toRealPath();
        Files.writeString(
                canonicalRoot.resolve("prometeu.json"),
                """
                {"name":"app","version":"1.0.0","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[]}
                """);
        final var src = Files.createDirectories(canonicalRoot.resolve("src"));
        final var program = "//😀\r\n[Frame] fn frame() -> void {}\r\n";
        final var source = Files.writeString(src.resolve("main.pbs"), program);
        Files.writeString(src.resolve("mod.barrel"), "pub fn frame() -> void;\n");
        final var delegate = FrontendRegistryService.require("pbs");
        final var pbs = delegate.languageService().orElseThrow();
        final var provider =
                new FrontendProvider() {
                    @Override
                    public FrontendSpec specification() {
                        return delegate.specification();
                    }

                    @Override
                    public FrontendPhaseService compiler() {
                        return delegate.compiler();
                    }

                    @Override
                    public Optional<FrontendLanguageService> languageService() {
                        return Optional.of(
                                new FrontendLanguageService() {
                                    @Override
                                    public boolean codeActionsSupported() {
                                        return true;
                                    }

                                    @Override
                                    public Optional<FrontendEditorialContext>
                                            prepareEditorialContext(
                                                    FrontendPhaseContext phase, FileId file) {
                                        return pbs.prepareEditorialContext(phase, file);
                                    }

                                    @Override
                                    public List<FrontendCodeAction> codeActions(
                                            FrontendDocumentRequest request,
                                            FrontendEditorialContext editorial) {
                                        final int outOfBounds =
                                                program.getBytes(StandardCharsets.UTF_8).length + 1;
                                        return List.of(
                                                new FrontendCodeAction(
                                                        "Exact insertion",
                                                        "fixture",
                                                        source,
                                                        2,
                                                        2,
                                                        " "),
                                                new FrontendCodeAction(
                                                        "Inside emoji",
                                                        "fixture",
                                                        source,
                                                        3,
                                                        3,
                                                        " "),
                                                new FrontendCodeAction(
                                                        "Inside CRLF",
                                                        "fixture",
                                                        source,
                                                        7,
                                                        7,
                                                        " "),
                                                new FrontendCodeAction(
                                                        "Past EOF",
                                                        "fixture",
                                                        source,
                                                        outOfBounds,
                                                        outOfBounds,
                                                        " "),
                                                new FrontendCodeAction(
                                                        "Other file",
                                                        "fixture",
                                                        src.resolve("other.pbs"),
                                                        2,
                                                        2,
                                                        " "));
                                    }
                                });
                    }
                };
        final var bridge = new CompilerLanguageServiceBridge(ignored -> provider);
        final var result =
                bridge.codeActions(
                        new LspProjectContext("app", "pbs", canonicalRoot),
                        source.toUri().toString(),
                        program,
                        List.of(
                                new BaselineCodeActionDiagnostic("fixture", 0, 2, 0, 2),
                                new BaselineCodeActionDiagnostic("fixture", 0, 4, 0, 4),
                                new BaselineCodeActionDiagnostic("fixture", 2, 0, 2, 0)));
        assertEquals(1, result.actions().size(), result::toString);
        assertEquals("Exact insertion", result.actions().getFirst().title());
    }

    private static String sourceSlice(
            final String source,
            final int startLine,
            final int startCharacter,
            final int endLine,
            final int endCharacter) {
        final DocumentPositionMapper mapper = new DocumentPositionMapper(source);
        final byte[] bytes = source.getBytes(StandardCharsets.UTF_8);
        final int start = mapper.byteOffsetOf(startLine, startCharacter);
        final int end = mapper.byteOffsetOf(endLine, endCharacter);
        return new String(bytes, start, Math.max(0, end - start), StandardCharsets.UTF_8);
    }

    @Test
    void documentSymbolsUseAstHierarchyOfTheOpenPbsFile() {
        final Path projectRoot =
                findRepoRoot(Path.of("").toAbsolutePath().normalize())
                        .resolve("test-projects")
                        .resolve("pong")
                        .toAbsolutePath()
                        .normalize();
        final Path documentPath = projectRoot.resolve("src/game/court.pbs");
        final String overlay =
                """
                import { Gfx } from @sdk:gfx;

                declare struct Vec(x: int) {
                  ctor make(x: int) { return; }
                  fn blend(dx: int, dy: int) -> int { return dx; }
                }

                fn helper() -> int { return 42; }
                fn helper(value: int) -> int { return value; }

                fn frame() -> void {
                  let local = 1;
                  helper(local);
                }
                """;
        final CompilerLanguageServiceBridge bridge = new CompilerLanguageServiceBridge();
        final var symbols =
                bridge.documentSymbols(
                                new LspProjectContext("pong", "pbs", projectRoot),
                                documentPath.toUri().toString(),
                                overlay)
                        .symbols();

        assertEquals(
                List.of("Vec", "helper", "helper", "frame"),
                symbols.stream().map(symbol -> symbol.name()).toList());
        assertTrue(
                symbols.stream()
                        .noneMatch(symbol ->
                                symbol.name().equals("Gfx") || symbol.name().equals("local")));
        final var vec = symbols.getFirst();
        assertEquals(BaselineDocumentSymbolKind.STRUCT, vec.kind());
        assertEquals(
                List.of("x", "make", "blend"),
                vec.children().stream().map(symbol -> symbol.name()).toList());
        assertEquals("(dx: int, dy: int) -> int", vec.children().get(2).detail());
        assertEquals("helper", symbols.get(1).name());
        assertEquals("helper", symbols.get(2).name());
        assertNotEquals(symbols.get(1).detail(), symbols.get(2).detail());
    }

    @Test
    void workspaceSymbolsSearchPhysicalNamedDeclarationsWithoutAnOpenDocument(
            @TempDir Path temporary) throws IOException {
        final Path projectRoot = temporary.toRealPath();
        Files.createDirectories(projectRoot.resolve("src"));
        Files.writeString(
                projectRoot.resolve("prometeu.json"),
                """
                {"name":"main","version":"1.0.0","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[]}
                """);
        Files.writeString(
                projectRoot.resolve("src/main.pbs"),
                """
                import { Log } from @sdk:log;
                import { Composer } from @sdk:composer;
                declare struct Bla(a: int) {}
                [Init] fn init() -> void {}
                [Frame] fn frame() -> void {}
                """);
        Files.writeString(
                projectRoot.resolve("src/mod.barrel"),
                """
                pub struct Bla;
                pub fn init() -> void;
                pub fn frame() -> void;
                """);
        final CompilerLanguageServiceBridge bridge = new CompilerLanguageServiceBridge();
        final var context = new LspProjectContext("main", "pbs", projectRoot);

        final var frameHits = bridge.workspaceSymbols(context, "frame");
        assertTrue(
                frameHits.symbols().stream()
                        .anyMatch(symbol ->
                                symbol.name().equals("frame") && symbol.containerName().isEmpty()));
        assertTrue(
                frameHits.symbols().stream().allMatch(symbol -> symbol.uri().contains("main.pbs")));

        final var caseInsensitive = bridge.workspaceSymbols(context, "BLA");
        assertTrue(
                caseInsensitive.symbols().stream()
                        .anyMatch(symbol ->
                                symbol.name().equals("Bla") && symbol.containerName().isEmpty()));

        final var all = bridge.workspaceSymbols(context, "");
        assertTrue(
                all.symbols().stream()
                        .anyMatch(symbol ->
                                symbol.name().equals("a") && symbol.containerName().equals("Bla")));
        assertTrue(all.symbols().stream().anyMatch(symbol -> symbol.name().equals("init")));
        assertTrue(
                all.symbols().stream()
                        .noneMatch(symbol ->
                                symbol.name().equals("Gfx")
                                        || symbol.name().equals("Log")
                                        || symbol.name().equals("Composer")));
        assertTrue(isSortedByNameThenUriThenOffset(all.symbols()));

        final var stdlibMiss = bridge.workspaceSymbols(context, "Gfx");
        assertTrue(stdlibMiss.symbols().isEmpty());

        final var missing =
                new CompilerLanguageServiceBridge.CatalogMember(
                        FrontendBundledSources.Family.SDK,
                        List.of("missing-module"),
                        "missing.pbs",
                        "missing",
                        "missing-module/missing.pbs");
        final var catalog =
                bridge.documentationSymbols(context, List.of(missing), Locale.ENGLISH, 1, () -> {})
                        .orElseThrow();
        assertTrue(catalog.partial());
        assertTrue(
                catalog.symbols().stream()
                        .anyMatch(symbol -> symbol.symbol().name().equals("frame")));
    }

    private boolean isSortedByNameThenUriThenOffset(final List<BaselineWorkspaceSymbol> symbols) {
        for (int index = 1; index < symbols.size(); index += 1) {
            final var previous = symbols.get(index - 1);
            final var current = symbols.get(index);
            final int nameOrder =
                    String.CASE_INSENSITIVE_ORDER.compare(previous.name(), current.name());
            if (nameOrder > 0) {
                return false;
            }
            if (nameOrder == 0) {
                final int uriOrder = previous.uri().compareTo(current.uri());
                if (uriOrder > 0) {
                    return false;
                }
                if (uriOrder == 0 && previous.startLine() > current.startLine()) {
                    return false;
                }
            }
        }
        return true;
    }

    @Test
    void describeServerPublishesFrontendVisualThemes() {
        final CompilerLanguageServiceBridge bridge = new CompilerLanguageServiceBridge();

        final var description =
                bridge.describeServer(new LspProjectContext("main", "pbs", Path.of(".")));

        assertEquals("pbs", description.frontendLanguageId());
        assertEquals("pbs-default", description.activeVisualThemeId());
        assertTrue(description.completionSupported());
        assertTrue(description.signatureHelpSupported());
        assertEquals(List.of("(", ","), description.signatureHelpTriggerCharacters());
        assertEquals(List.of(","), description.signatureHelpRetriggerCharacters());
        assertTrue(description.definitionSupported());
        assertTrue(description.referencesSupported());
        assertTrue(description.documentSymbolsSupported());
        assertTrue(description.workspaceSymbolsSupported());
        assertTrue(description.renameSupported());
        assertTrue(description.codeActionsSupported());
        assertTrue(description.documentLinksSupported());
        assertTrue(description.foldingRangesSupported());
        assertTrue(description.selectionRangesSupported());
        assertTrue(description.formattingSupported());
        assertTrue(description.callHierarchySupported());
        assertTrue(description.semanticHostProjections().isEmpty());
        assertEquals("pbs-default", description.activeVisualThemeId());
        assertEquals(
                List.of("pbs-default", "pbs-light"),
                description.visualThemes().stream().map(BaselineVisualTheme::themeId).toList());
        assertEquals(
                List.of(BaselineVisualTheme.ThemeTone.DARK, BaselineVisualTheme.ThemeTone.LIGHT),
                description.visualThemes().stream().map(BaselineVisualTheme::tone).toList());
        assertEquals(30, description.semanticTokenTypes().size());
        for (final var theme : description.visualThemes()) {
            assertEquals(
                    description.semanticTokenTypes(),
                    theme.tokenStyles().stream().map(BaselineTokenStyle::semanticKey).toList());
        }
        final var dark = description.visualThemes().getFirst();
        assertEquals("PBS Default", dark.displayName());
        assertEquals("#d9e2ec", dark.editorPalette().baseForeground());
        assertTrue(
                dark.tokenStyles().stream()
                        .anyMatch(tokenStyle ->
                                tokenStyle.semanticKey().equals("pbs-keyword")
                                        && tokenStyle.foreground().equals("#7fb8ff")));
        assertTrue(
                dark.tokenStyles().stream()
                        .anyMatch(tokenStyle ->
                                tokenStyle.semanticKey().equals("pbs-comment")
                                        && tokenStyle.foreground().equals("#8b949e")
                                        && tokenStyle.italic()));
    }

    @Test
    void documentLinksSkipVirtualStdlibImports() throws IOException {
        final Path projectRoot =
                findRepoRoot(Path.of("").toAbsolutePath().normalize())
                        .resolve("test-projects")
                        .resolve("pong")
                        .toAbsolutePath()
                        .normalize();
        final Path documentPath = projectRoot.resolve("src/game/court.pbs");
        final String text = Files.readString(documentPath);
        final CompilerLanguageServiceBridge bridge = new CompilerLanguageServiceBridge();

        final var links =
                bridge.documentLinks(
                        new LspProjectContext("pong", "pbs", projectRoot),
                        documentPath.toUri().toString(),
                        text);

        assertTrue(links.links().isEmpty());
    }

    @Test
    void documentLinksPointAtThePhysicalModuleFile(@TempDir final Path tempDir) throws IOException {
        final Path projectRoot = tempDir.resolve("app");
        final Path sourceA = projectRoot.resolve("src").resolve("a").resolve("source.pbs");
        final Path sourceB = projectRoot.resolve("src").resolve("b").resolve("source.pbs");
        Files.createDirectories(sourceA.getParent());
        Files.createDirectories(sourceB.getParent());
        Files.writeString(
                projectRoot.resolve("prometeu.json"),
                """
                {
                  "name": "app",
                  "version": "1.0.0",
                  "language": "pbs",
                  "stdlib": "1",
                  "target": "Game",
                  "manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies": []
                }
                """);
        Files.writeString(
                sourceA,
                """
                fn target() -> int {
                  return 1;
                }
                """);
        Files.writeString(sourceA.getParent().resolve("mod.barrel"), "pub fn target() -> int;\n");
        final String caller =
                """
                import { target } from @app:a;
                import { Log } from @sdk:log;
                import { Missing } from @app:missing;

                fn caller() -> int {
                  return target();
                }
                """;
        Files.writeString(sourceB, caller);
        Files.writeString(sourceB.getParent().resolve("mod.barrel"), "pub fn caller() -> int;\n");
        final Path realRoot = projectRoot.toRealPath();
        final Path realA = sourceA.toRealPath();
        final Path realB = sourceB.toRealPath();
        final CompilerLanguageServiceBridge bridge = new CompilerLanguageServiceBridge();

        final var links =
                bridge.documentLinks(
                        new LspProjectContext("app", "pbs", realRoot),
                        realB.toUri().toString(),
                        caller);

        assertEquals(1, links.links().size());
        final var link = links.links().getFirst();
        assertEquals(realA.toUri().toString(), link.targetUri());
        final int start =
                new DocumentPositionMapper(caller)
                        .byteOffsetOf(link.startLine(), link.startCharacter());
        final int end =
                new DocumentPositionMapper(caller)
                        .byteOffsetOf(link.endLine(), link.endCharacter());
        assertEquals(
                "@app:a",
                new String(
                        caller.getBytes(StandardCharsets.UTF_8),
                        start,
                        end - start,
                        StandardCharsets.UTF_8));
    }

    private Path findRepoRoot(final Path start) {
        var current = start;
        while (current != null) {
            if (Files.exists(current.resolve("settings.gradle.kts"))
                    && Files.exists(
                            current.resolve("test-projects")
                                    .resolve("pong")
                                    .resolve("prometeu.json"))) {
                return current;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("unable to locate repository root from " + start);
    }

    private static final class CompileOnlyFrontendProvider implements FrontendProvider {
        private final FrontendSpec specification =
                FrontendSpec.builder()
                        .languageId("compile-only")
                        .allowedExtensions(ReadOnlySet.from("co"))
                        .sourceRoots(ReadOnlySet.from("src"))
                        .build();
        private final FrontendPhaseService compiler = new CompileOnlyFrontendPhaseService();

        @Override
        public FrontendSpec specification() {
            return specification;
        }

        @Override
        public FrontendPhaseService compiler() {
            return compiler;
        }
    }

    private static final class CompileOnlyFrontendPhaseService implements FrontendPhaseService {
        @Override
        public IRBackend compile(
                final FrontendPhaseContext request,
                final DiagnosticSink diagnostics,
                final LogAggregator logs,
                final BuildingIssueSink issues) {
            return IRBackend.builder().build();
        }
    }
}
