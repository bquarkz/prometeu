package p.studio.lsp.services.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletionException;
import org.eclipse.lsp4j.Hover;
import org.eclipse.lsp4j.InitializeParams;
import org.eclipse.lsp4j.InitializeResult;
import org.eclipse.lsp4j.MessageParams;
import org.eclipse.lsp4j.PublishDiagnosticsParams;
import org.eclipse.lsp4j.SemanticTokens;
import org.eclipse.lsp4j.SignatureHelp;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.services.TextDocumentService;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import p.studio.lsp.messages.BaselineCompletion;
import p.studio.lsp.messages.BaselineCompletionItem;
import p.studio.lsp.messages.BaselineCompletionItemKind;
import p.studio.lsp.messages.BaselineDefinition;
import p.studio.lsp.messages.BaselineDocumentAnalysis;
import p.studio.lsp.messages.BaselineEditorPalette;
import p.studio.lsp.messages.BaselineHover;
import p.studio.lsp.messages.BaselineSemanticHostProjection;
import p.studio.lsp.messages.BaselineSemanticHostProjectionEntry;
import p.studio.lsp.messages.BaselineSemanticTokens;
import p.studio.lsp.messages.BaselineServerDescription;
import p.studio.lsp.messages.BaselineSignature;
import p.studio.lsp.messages.BaselineSignatureHelp;
import p.studio.lsp.messages.BaselineTokenStyle;
import p.studio.lsp.messages.BaselineVisualTheme;
import p.studio.lsp.messages.LspProjectContext;
import p.studio.lsp.services.LanguageServiceBridge;
import p.studio.lsp.services.protocol.mapping.ProtocolMessageMapper;

class PrometeuLanguageServerTest {

    @Test
    void initializeDelegatesThroughBridgeAndMapper() {
        final RecordingBridge bridge = new RecordingBridge();
        final RecordingMapper mapper = new RecordingMapper();
        final InitializeResult expected = new InitializeResult();
        mapper.initializeResult = expected;

        final PrometeuLanguageServer server =
                new PrometeuLanguageServer(
                        new LspProjectContext("demo", "pbs", Path.of(".")),
                        bridge,
                        mapper,
                        new NoopTextDocumentService(),
                        new PrometeuWorkspaceService());

        final InitializeParams params = new InitializeParams();
        params.setRootUri(Path.of(".").toAbsolutePath().normalize().toUri().toString());

        final InitializeResult result = server.initialize(params).join();

        assertSame(expected, result);
        assertEquals(1, bridge.describeServerCalls);
        assertSame(bridge.serverDescription, mapper.lastServerDescription);
        assertEquals("pbs", bridge.serverDescription.frontendLanguageId());
    }

    @Test
    void initializeRejectsClientBoundToDifferentProjectRoot() {
        final RecordingBridge bridge = new RecordingBridge();
        final RecordingMapper mapper = new RecordingMapper();
        final PrometeuLanguageServer server =
                new PrometeuLanguageServer(
                        new LspProjectContext("demo", "pbs", Path.of("/tmp/studio-project")),
                        bridge,
                        mapper,
                        new NoopTextDocumentService(),
                        new PrometeuWorkspaceService());

        final InitializeParams params = new InitializeParams();
        params.setRootUri(Path.of("/tmp/another-project").toUri().toString());

        final CompletionException failure =
                Assertions.assertThrows(
                        CompletionException.class, () -> server.initialize(params).join());

        final ResponseErrorException responseError =
                assertInstanceOf(ResponseErrorException.class, failure.getCause());
        assertTrue(responseError.getMessage().contains("/tmp/studio-project"));
        assertEquals(0, bridge.describeServerCalls);
    }

    private static final class RecordingBridge implements LanguageServiceBridge {
        private int describeServerCalls;
        private final BaselineServerDescription serverDescription =
                new BaselineServerDescription(
                        "demo",
                        "1",
                        "pbs",
                        true,
                        true,
                        true,
                        true,
                        true,
                        true,
                        true,
                        true,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false,
                        List.of(),
                        List.of(
                                new BaselineSemanticHostProjection(
                                        "sample-host",
                                        List.of(
                                                new BaselineSemanticHostProjectionEntry(
                                                        "demo-keyword",
                                                        "keyword",
                                                        List.of(),
                                                        "variable",
                                                        List.of())))),
                        List.of(
                                new BaselineVisualTheme(
                                        "demo-default",
                                        "Demo Default",
                                        new BaselineEditorPalette(
                                                "#111111", "#222222", "#333333", "#444444",
                                                "#555555", "#666666", "#777777"),
                                        List.of(
                                                new BaselineTokenStyle(
                                                        "demo-keyword",
                                                        "#888888",
                                                        false,
                                                        false,
                                                        false)))),
                        "demo-default");

        @Override
        public BaselineServerDescription describeServer(final LspProjectContext project) {
            describeServerCalls++;
            return serverDescription;
        }

        @Override
        public BaselineDocumentAnalysis analyzeDocument(
                final LspProjectContext project, final String documentUri, final String text) {
            return new BaselineDocumentAnalysis(List.of());
        }

        @Override
        public BaselineCompletion completion(
                final LspProjectContext project,
                final String documentUri,
                final String text,
                final int line,
                final int character) {
            return new BaselineCompletion(
                    false,
                    List.of(
                            new BaselineCompletionItem(
                                    "demo", BaselineCompletionItemKind.FUNCTION, "", "")));
        }

        @Override
        public BaselineHover hover(
                final LspProjectContext project,
                final String documentUri,
                final String text,
                final int line,
                final int character) {
            return new BaselineHover("hover");
        }

        @Override
        public BaselineDefinition definition(
                final LspProjectContext project,
                final String documentUri,
                final String text,
                final int line,
                final int character) {
            return BaselineDefinition.empty();
        }

        @Override
        public p.studio.lsp.messages.BaselineReferences references(
                final LspProjectContext project,
                final String documentUri,
                final String text,
                final int line,
                final int character,
                final boolean includeDeclaration) {
            return p.studio.lsp.messages.BaselineReferences.empty();
        }

        @Override
        public p.studio.lsp.messages.BaselineDocumentSymbols documentSymbols(
                final LspProjectContext project, final String documentUri, final String text) {
            return p.studio.lsp.messages.BaselineDocumentSymbols.empty();
        }

        @Override
        public p.studio.lsp.messages.BaselineWorkspaceSymbols workspaceSymbols(
                final LspProjectContext project, final String query) {
            return p.studio.lsp.messages.BaselineWorkspaceSymbols.empty();
        }

        @Override
        public p.studio.lsp.messages.BaselinePrepareRename prepareRename(
                final LspProjectContext project,
                final String documentUri,
                final String text,
                final int line,
                final int character) {
            return p.studio.lsp.messages.BaselinePrepareRename.none();
        }

        @Override
        public p.studio.lsp.messages.BaselineRename rename(
                final LspProjectContext project,
                final String documentUri,
                final String text,
                final int line,
                final int character,
                final String newName) {
            return p.studio.lsp.messages.BaselineRename.unsupported();
        }

        @Override
        public BaselineSignatureHelp signatureHelp(
                final LspProjectContext project,
                final String documentUri,
                final String text,
                final int line,
                final int character) {
            return new BaselineSignatureHelp(
                    List.of(new BaselineSignature("demo()", List.of(), "")), 0, 0);
        }

        @Override
        public BaselineSemanticTokens semanticTokens(
                final LspProjectContext context, final String documentUri, final String text) {
            return new BaselineSemanticTokens(List.of(), List.of());
        }

        @Override
        public p.studio.lsp.messages.BaselineCodeActions codeActions(
                final LspProjectContext context,
                final String documentUri,
                final String text,
                final java.util.List<p.studio.lsp.messages.BaselineCodeActionDiagnostic>
                        diagnostics) {
            return p.studio.lsp.messages.BaselineCodeActions.empty();
        }

        @Override
        public String onSave(final LspProjectContext project, final String documentUri) {
            return "saved";
        }
    }

    private static final class RecordingMapper implements ProtocolMessageMapper {
        private InitializeResult initializeResult;
        private BaselineServerDescription lastServerDescription;

        @Override
        public InitializeResult mapInitializeResult(final BaselineServerDescription description) {
            lastServerDescription = description;
            return initializeResult;
        }

        @Override
        public PublishDiagnosticsParams mapDiagnostics(
                final String uri, final BaselineDocumentAnalysis analysis) {
            throw new UnsupportedOperationException();
        }

        @Override
        public PublishDiagnosticsParams emptyDiagnostics(final String uri) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Hover mapHover(final BaselineHover hover) {
            throw new UnsupportedOperationException();
        }

        @Override
        public java.util.List<org.eclipse.lsp4j.Location> mapDefinition(
                final BaselineDefinition definition) {
            throw new UnsupportedOperationException();
        }

        @Override
        public java.util.List<org.eclipse.lsp4j.Location> mapReferences(
                final p.studio.lsp.messages.BaselineReferences references) {
            throw new UnsupportedOperationException();
        }

        @Override
        public java.util.List<org.eclipse.lsp4j.DocumentSymbol> mapDocumentSymbols(
                final p.studio.lsp.messages.BaselineDocumentSymbols symbols) {
            throw new UnsupportedOperationException();
        }

        @Override
        public java.util.List<org.eclipse.lsp4j.SymbolInformation> mapWorkspaceSymbols(
                final p.studio.lsp.messages.BaselineWorkspaceSymbols symbols) {
            throw new UnsupportedOperationException();
        }

        @Override
        public org.eclipse.lsp4j.jsonrpc.messages.Either3<
                        org.eclipse.lsp4j.Range,
                        org.eclipse.lsp4j.PrepareRenameResult,
                        org.eclipse.lsp4j.PrepareRenameDefaultBehavior>
                mapPrepareRename(final p.studio.lsp.messages.BaselinePrepareRename prepareRename) {
            throw new UnsupportedOperationException();
        }

        @Override
        public org.eclipse.lsp4j.WorkspaceEdit mapRename(
                final p.studio.lsp.messages.BaselineRename rename) {
            throw new UnsupportedOperationException();
        }

        @Override
        public java.util.List<
                        org.eclipse.lsp4j.jsonrpc.messages.Either<
                                org.eclipse.lsp4j.Command, org.eclipse.lsp4j.CodeAction>>
                mapCodeActions(
                        final p.studio.lsp.messages.BaselineCodeActions actions,
                        final java.util.List<org.eclipse.lsp4j.Diagnostic> contextDiagnostics) {
            throw new UnsupportedOperationException();
        }

        @Override
        public org.eclipse.lsp4j.CompletionList mapCompletion(final BaselineCompletion completion) {
            throw new UnsupportedOperationException();
        }

        @Override
        public SignatureHelp mapSignatureHelp(final BaselineSignatureHelp signatureHelp) {
            throw new UnsupportedOperationException();
        }

        @Override
        public SemanticTokens mapSemanticTokens(final BaselineSemanticTokens semanticTokens) {
            throw new UnsupportedOperationException();
        }

        @Override
        public MessageParams mapInfoMessage(final String message) {
            final MessageParams params = new MessageParams();
            params.setMessage(message);
            return params;
        }

        @Override
        public MessageParams mapErrorMessage(final String message) {
            final MessageParams params = new MessageParams();
            params.setMessage(message);
            return params;
        }

        @Override
        public MessageParams mapWarningMessage(final String message) {
            final MessageParams params = new MessageParams();
            params.setMessage(message);
            return params;
        }
    }

    private static final class NoopTextDocumentService implements TextDocumentService {
        @Override
        public void didOpen(final org.eclipse.lsp4j.DidOpenTextDocumentParams params) {}

        @Override
        public void didChange(final org.eclipse.lsp4j.DidChangeTextDocumentParams params) {}

        @Override
        public void didClose(final org.eclipse.lsp4j.DidCloseTextDocumentParams params) {}

        @Override
        public void didSave(final org.eclipse.lsp4j.DidSaveTextDocumentParams params) {}
    }
}
