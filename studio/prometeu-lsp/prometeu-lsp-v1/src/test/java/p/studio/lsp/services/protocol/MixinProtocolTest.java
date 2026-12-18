package p.studio.lsp.services.protocol;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.stream.Collectors;
import org.eclipse.lsp4j.*;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.services.TextDocumentService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.lsp.messages.LspProjectContext;
import p.studio.lsp.services.compiler.CompilerLanguageServiceBridge;

class MixinProtocolTest {
    @TempDir Path root;
    private static final String SOURCE =
            """
            declare mixin Base {
                private fn sample() -> int { return 7; }
                fn read() -> int { return this.sample(); }
            }
            declare mixin Tool extends Base;
            declare struct Meter with Tool {
                private fn sample() -> int { return 9; }
                fn local() -> int { return this.sample(); }
            }
            fn run() -> int { let m = new Meter(); return m.read(); }
            """;

    @Test
    void constructorHelpIncludesDefaultsFromMixinComposition() throws Exception {
        root = root.toRealPath();
        var src = Files.createDirectories(root.resolve("src"));
        Files.writeString(
                root.resolve("prometeu.json"),
                "{\"name\":\"yard\",\"version\":\"1\",\"language\":\"pbs\",\"stdlib\":\"1\",\"target\":\"Game\",\"manifest_version\":2,\"app_id\":\"12345678-1234-4234-8234-1234deadbeef\",\"identity_sha256\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\",\"dependencies\":[]}");
        var source =
                """
                declare mixin Counter(pub mut count: int = 0);
                declare struct Ready with Counter pub mut (enabled: bool = false);
                declare mixin Fixed(pub id: int = 1);
                declare struct Required with Fixed pub mut (enabled: bool = false);
                fn run() { let a = new Ready(); let b = new Required(1, false); }
                """;
        var path = src.resolve("main.pbs");
        Files.writeString(path, source);
        var server =
                new PrometeuLanguageServer(
                        new LspProjectContext("yard", "pbs", root),
                        new CompilerLanguageServiceBridge());
        var init = new InitializeParams();
        init.setRootUri(root.toUri().toString());
        init.setCapabilities(new ClientCapabilities());
        server.initialize(init).join();
        var doc = new TextDocumentIdentifier(path.toUri().toString());
        var api = server.getTextDocumentService();
        try {
            api.didOpen(
                    new DidOpenTextDocumentParams(
                            new TextDocumentItem(doc.getUri(), "pbs", 1, source)));
            var line = source.lines().toList().get(4);
            var ready =
                    api.signatureHelp(
                                    new SignatureHelpParams(
                                            doc,
                                            new Position(
                                                    4,
                                                    line.indexOf("new Ready(")
                                                            + "new Ready(".length())))
                            .join();
            assertNotNull(ready);
            assertTrue(
                    ready.getSignatures().stream().anyMatch(s -> s.getLabel().equals("Ready()")),
                    ready::toString);
            var required =
                    api.signatureHelp(
                                    new SignatureHelpParams(
                                            doc,
                                            new Position(
                                                    4,
                                                    line.indexOf("new Required(")
                                                            + "new Required(".length())))
                            .join();
            assertNotNull(required);
            assertFalse(
                    required.getSignatures().stream()
                            .anyMatch(s -> s.getLabel().equals("Required()")),
                    required::toString);
            assertTrue(
                    required.getSignatures().stream()
                            .anyMatch(s ->
                                    s.getLabel().contains("id: int")
                                            && s.getLabel().contains("enabled: bool")),
                    required::toString);
        } finally {
            api.didClose(new DidCloseTextDocumentParams(doc));
            server.disconnected();
        }
    }

    @Test
    void editorUsesOriginalPrivateDeclarationsAndOffersPublicMembers() throws Exception {
        root = root.toRealPath();
        var src = Files.createDirectories(root.resolve("src"));
        Files.writeString(
                root.resolve("prometeu.json"),
                "{\"name\":\"yard\",\"version\":\"1\",\"language\":\"pbs\",\"stdlib\":\"1\",\"target\":\"Game\",\"manifest_version\":2,\"app_id\":\"12345678-1234-4234-8234-1234deadbeef\",\"identity_sha256\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\",\"dependencies\":[]}");
        var path = src.resolve("main.pbs");
        Files.writeString(path, SOURCE);
        var server =
                new PrometeuLanguageServer(
                        new LspProjectContext("yard", "pbs", root),
                        new CompilerLanguageServiceBridge());
        var init = new InitializeParams();
        init.setRootUri(root.toUri().toString());
        init.setCapabilities(new ClientCapabilities());
        init.getCapabilities()
                .setExperimental(Map.of("prometeuDiagnosticAnalysis", Map.of("version", 1)));
        server.initialize(init).join();
        var doc = new TextDocumentIdentifier(path.toUri().toString());
        var api = server.getTextDocumentService();
        try {
            api.didOpen(
                    new DidOpenTextDocumentParams(
                            new TextDocumentItem(doc.getUri(), "pbs", 1, SOURCE)));
            var use = new Position(2, SOURCE.lines().toList().get(2).indexOf("this.sample") + 7);
            var definitions = api.definition(new DefinitionParams(doc, use)).join().getLeft();
            assertEquals(
                    List.of(1),
                    definitions.stream().map(l -> l.getRange().getStart().getLine()).toList());
            assertNotNull(api.hover(new HoverParams(doc, use)).join());
            var refs =
                    api.references(new ReferenceParams(doc, use, new ReferenceContext(true)))
                            .join();
            assertEquals(
                    Set.of(1, 2),
                    refs.stream()
                            .map(l -> l.getRange().getStart().getLine())
                            .collect(Collectors.toSet()));
            var changed = api.rename(new RenameParams(doc, use, "baseSample")).join();
            var edits = changed.getChanges().get(doc.getUri());
            assertEquals(
                    List.of(1, 2),
                    edits.stream().map(e -> e.getRange().getStart().getLine()).sorted().toList());
            int position = SOURCE.lines().toList().get(9).indexOf("m.read") + 2;
            var inheritedHover =
                    api.hover(new HoverParams(doc, new Position(9, position + 1))).join();
            assertTrue(inheritedHover.toString().contains("Base"), inheritedHover::toString);
            var completed =
                    api.completion(new CompletionParams(doc, new Position(9, position)))
                            .join()
                            .getRight();
            var names = completed.getItems().stream().map(CompletionItem::getLabel).toList();
            assertTrue(names.contains("read"), names.toString());
            assertFalse(names.contains("sample"), names.toString());
            var tokens = api.semanticTokensFull(new SemanticTokensParams(doc)).join();
            assertFalse(tokens.getData().isEmpty());
            var bad =
                    SOURCE
                            + """
                            declare contract R { fn n() -> int; }
                            sealed implements R for Base using b { fn n()->int { return 1; } }
                            override implements R for Meter using m { fn n()->int { return 2; } }
                            """;
            var changedDoc = new VersionedTextDocumentIdentifier(doc.getUri(), 2);
            api.didChange(
                    new DidChangeTextDocumentParams(
                            changedDoc, List.of(new TextDocumentContentChangeEvent(bad))));
            var digest =
                    HexFormat.of()
                            .formatHex(
                                    MessageDigest.getInstance("SHA-256")
                                            .digest(bad.getBytes(StandardCharsets.UTF_8)));
            var analysis =
                    server.documentAnalysis(
                                    new ExternalSourceLanguageServer.DiagnosticAnalysisRequest(
                                            changedDoc, digest))
                            .join();
            assertTrue(analysis.toString().contains("E_SEM_MIXIN_SEALED"), analysis::toString);
        } finally {
            api.didClose(new DidCloseTextDocumentParams(doc));
            server.disconnected();
        }
    }

    @Test
    void baseUsesPreviousImplementationAcrossDocuments() throws Exception {
        root = root.toRealPath();
        var src = Files.createDirectories(root.resolve("src"));
        Files.writeString(
                root.resolve("prometeu.json"),
                "{\"name\":\"yard\",\"version\":\"1\",\"language\":\"pbs\",\"stdlib\":\"1\",\"target\":\"Game\",\"manifest_version\":2,\"app_id\":\"12345678-1234-4234-8234-1234deadbeef\",\"identity_sha256\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\",\"dependencies\":[]}");
        var ancestor =
                """
                import { Readout } from @yard:contracts;
                declare contract Other { fn read(input: int) -> int; fn extra() -> int; }
                declare mixin Counter;
                implements Readout<int> for Counter using c {
                    fn read(input: int) -> int { return input; }
                    fn reset() -> int { return 0; }
                    fn reset(seed: int) -> int { return seed; }
                }
                implements Other for Counter using c {
                    fn read(input: int) -> int { return 0; }
                    fn extra() -> int { return 0; }
                }
                declare mixin Middle extends Counter;
                override implements Readout<int> for Middle using m {
                    fn read(value: int) -> int { return base.read(value); }
                    fn reset() -> int { return 1; }
                    fn reset(seed: int) -> int { return seed; }
                }
                """;
        var concrete =
                """
                import { Readout as MeterReadout } from @yard:contracts;
                declare mixin Forward extends Middle;
                declare struct Meter with Forward;
                override implements MeterReadout<int> for Meter using m {
                    fn read(input: int) -> int { return base.read(input) + base.read(input); }
                    fn reset() -> int {
                        let initial = base.read(0);
                        let base = new Local();
                        return initial + base.read(0);
                    }
                    fn reset(seed: int) -> int { return base.reset(seed); }
                }
                declare struct Local() { fn read(local: int) -> int { return local; } }
                """;
        var contracts = Files.createDirectories(src.resolve("contracts"));
        Files.writeString(
                contracts.resolve("readout.pbs"),
                "declare contract Readout<T> { fn read(input: T) -> T; fn reset() -> int; fn reset(seed: int) -> int; }");
        Files.writeString(contracts.resolve("mod.barrel"), "pub contract Readout<T>;");
        var ancestorPath = src.resolve("layers.pbs");
        var path = src.resolve("main.pbs");
        Files.writeString(ancestorPath, ancestor);
        Files.writeString(path, concrete);
        var server =
                new PrometeuLanguageServer(
                        new LspProjectContext("yard", "pbs", root),
                        new CompilerLanguageServiceBridge());
        var init = new InitializeParams();
        init.setRootUri(root.toUri().toString());
        var capabilities = new ClientCapabilities();
        capabilities.setExperimental(Map.of("prometeuDiagnosticAnalysis", Map.of("version", 1)));
        init.setCapabilities(capabilities);
        server.initialize(init).join();
        var doc = new TextDocumentIdentifier(path.toUri().toString());
        var ancestorDoc = new TextDocumentIdentifier(ancestorPath.toUri().toString());
        var api = server.getTextDocumentService();
        try {
            api.didOpen(
                    new DidOpenTextDocumentParams(
                            new TextDocumentItem(doc.getUri(), "pbs", 1, concrete)));
            api.didOpen(
                    new DidOpenTextDocumentParams(
                            new TextDocumentItem(ancestorDoc.getUri(), "pbs", 1, ancestor)));
            var use = positionAt(concrete, 4, "base.read", "base.".length());
            var target = api.definition(new DefinitionParams(doc, use)).join().getLeft().getFirst();
            assertEquals(ancestorDoc.getUri(), target.getUri());
            assertEquals(14, target.getRange().getStart().getLine());
            var ancestorCall = positionAt(ancestor, 14, "base.read", "base.".length());
            var ancestorTarget =
                    api.definition(new DefinitionParams(ancestorDoc, ancestorCall))
                            .join()
                            .getLeft()
                            .getFirst();
            assertEquals(4, ancestorTarget.getRange().getStart().getLine());
            var hover = api.hover(new HoverParams(doc, use)).join().toString();
            assertTrue(hover.contains("Middle"), hover);
            assertTrue(hover.contains("read(value: int) -> int"), hover);
            var completion = api.completion(new CompletionParams(doc, use)).join().getRight();
            assertEquals(
                    Set.of("read", "reset"),
                    completion.getItems().stream()
                            .map(CompletionItem::getLabel)
                            .collect(Collectors.toSet()));
            var shadowed = positionAt(concrete, 8, "base.read", "base.".length());
            var shadowedHover = api.hover(new HoverParams(doc, shadowed)).join().toString();
            assertTrue(shadowedHover.contains("read(local: int) -> int"), shadowedHover);
            assertTrue(shadowedHover.contains("Local"), shadowedHover);
            var argument = positionAt(concrete, 4, "base.read(", "base.read(".length());
            var signatures =
                    api.signatureHelp(new SignatureHelpParams(doc, argument))
                            .join()
                            .getSignatures();
            assertEquals(
                    List.of("read(value: int) -> int"),
                    signatures.stream().map(SignatureInformation::getLabel).toList());
            var overload = positionAt(concrete, 10, "base.reset(", "base.reset(".length());
            var overloads =
                    api.signatureHelp(new SignatureHelpParams(doc, overload))
                            .join()
                            .getSignatures();
            assertEquals(
                    List.of("reset() -> int", "reset(seed: int) -> int"),
                    overloads.stream().map(SignatureInformation::getLabel).toList());
            var references =
                    api.references(new ReferenceParams(doc, use, new ReferenceContext(true)))
                            .join();
            assertEquals(
                    3L,
                    references.stream()
                            .filter(location -> location.getUri().equals(doc.getUri()))
                            .count());
            assertEquals(
                    Set.of(14),
                    references.stream()
                            .filter(location -> location.getUri().equals(ancestorDoc.getUri()))
                            .map(location -> location.getRange().getStart().getLine())
                            .collect(Collectors.toSet()));
            assertRenameRefused(api, doc, use);
            assertRenameRefused(
                    api, ancestorDoc, positionAt(ancestor, 14, "fn read", "fn ".length()));

            assertDiagnostic(
                    server,
                    doc,
                    2,
                    concrete.replace("let initial = base.read(0);", "let initial = base.extra();"),
                    "E_SEM_MIXIN_BASE_METHOD");
            assertDiagnostic(
                    server,
                    doc,
                    3,
                    concrete.replace("let initial = base.read(0);", "let initial = base;"),
                    "E_SEM_MIXIN_BASE_VALUE");
            assertDiagnostic(
                    server,
                    doc,
                    4,
                    concrete + "fn bad() -> int { return base.read(0); }",
                    "E_SEM_MIXIN_BASE_CONTEXT");
            assertDiagnostic(
                    server,
                    doc,
                    5,
                    concrete.replace(
                            "declare mixin Forward extends Middle;", "declare mixin Forward;"),
                    "E_SEM_MIXIN_BASE_MISSING");
            assertDiagnostic(
                    server,
                    doc,
                    6,
                    concrete.replace("with Forward", "with Locked")
                            + """
                            declare mixin Locked;
                            sealed implements MeterReadout<int> for Locked using l {
                                fn read(input: int) -> int { return input; }
                                fn reset() -> int { return 0; }
                                fn reset(seed: int) -> int { return seed; }
                            }
                            """,
                    "E_SEM_MIXIN_SEALED");
            assertTrue(
                    api.completion(new CompletionParams(doc, use))
                            .join()
                            .getRight()
                            .getItems()
                            .isEmpty());
            assertTrue(api.definition(new DefinitionParams(doc, use)).join().getLeft().isEmpty());
            var incomplete =
                    concrete.replace("let initial = base.read(0);", "let initial = base.;");
            api.didChange(
                    new DidChangeTextDocumentParams(
                            new VersionedTextDocumentIdentifier(doc.getUri(), 7),
                            List.of(new TextDocumentContentChangeEvent(incomplete))));
            var partial =
                    api.completion(
                                    new CompletionParams(
                                            doc,
                                            positionAt(incomplete, 6, "base.", "base.".length())))
                            .join()
                            .getRight();
            assertEquals(
                    Set.of("read", "reset"),
                    partial.getItems().stream()
                            .map(CompletionItem::getLabel)
                            .collect(Collectors.toSet()));
        } finally {
            api.didClose(new DidCloseTextDocumentParams(doc));
            api.didClose(new DidCloseTextDocumentParams(ancestorDoc));
            server.disconnected();
        }
    }

    private static Position positionAt(String source, int line, String token, int within) {
        return new Position(line, source.lines().toList().get(line).indexOf(token) + within);
    }

    private static void assertRenameRefused(
            TextDocumentService api, TextDocumentIdentifier doc, Position position) {
        assertNull(api.prepareRename(new PrepareRenameParams(doc, position)).join());
        var exception =
                assertThrows(
                        CompletionException.class,
                        () -> api.rename(new RenameParams(doc, position, "previousRead")).join());
        var response = assertInstanceOf(ResponseErrorException.class, exception.getCause());
        assertTrue(
                response.getMessage().contains("contract across its implementations"),
                response::getMessage);
    }

    private static void assertDiagnostic(
            PrometeuLanguageServer server,
            TextDocumentIdentifier doc,
            int version,
            String source,
            String code)
            throws Exception {
        var changed = new VersionedTextDocumentIdentifier(doc.getUri(), version);
        server.getTextDocumentService()
                .didChange(
                        new DidChangeTextDocumentParams(
                                changed, List.of(new TextDocumentContentChangeEvent(source))));
        var digest =
                HexFormat.of()
                        .formatHex(
                                MessageDigest.getInstance("SHA-256")
                                        .digest(source.getBytes(StandardCharsets.UTF_8)));
        var analysis =
                server.documentAnalysis(
                                new ExternalSourceLanguageServer.DiagnosticAnalysisRequest(
                                        changed, digest))
                        .join();
        assertTrue(analysis.toString().contains(code), analysis::toString);
    }
}
