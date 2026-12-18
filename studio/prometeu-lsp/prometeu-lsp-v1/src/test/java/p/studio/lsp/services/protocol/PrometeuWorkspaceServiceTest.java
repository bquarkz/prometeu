package p.studio.lsp.services.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import org.eclipse.lsp4j.SymbolInformation;
import org.eclipse.lsp4j.WorkspaceSymbolParams;
import org.junit.jupiter.api.Test;
import p.studio.lsp.messages.BaselineCompletion;
import p.studio.lsp.messages.BaselineDefinition;
import p.studio.lsp.messages.BaselineDocumentAnalysis;
import p.studio.lsp.messages.BaselineDocumentSymbolKind;
import p.studio.lsp.messages.BaselineDocumentSymbols;
import p.studio.lsp.messages.BaselineHover;
import p.studio.lsp.messages.BaselineReferences;
import p.studio.lsp.messages.BaselineSemanticTokens;
import p.studio.lsp.messages.BaselineServerDescription;
import p.studio.lsp.messages.BaselineSignatureHelp;
import p.studio.lsp.messages.BaselineWorkspaceSymbol;
import p.studio.lsp.messages.BaselineWorkspaceSymbols;
import p.studio.lsp.messages.LspProjectContext;
import p.studio.lsp.services.LanguageServiceBridge;
import p.studio.lsp.services.protocol.mapping.ProtocolMessageMapper;

final class PrometeuWorkspaceServiceTest {

    @Test
    void symbolDelegatesQueryWithoutADocumentUri() {
        final var bridge = new RecordingBridge();
        final var mapper = new RecordingMapper();
        final var project = new LspProjectContext("main", "pbs", Path.of("."));
        final var service = new PrometeuWorkspaceService(project, bridge, mapper);

        final var result = service.symbol(new WorkspaceSymbolParams("blend")).join();

        assertTrue(result.isLeft());
        assertSame(mapper.workspaceSymbols, result.getLeft());
        assertEquals("blend", bridge.lastQuery);
        assertSame(project, bridge.lastContext);
    }

    private static final class RecordingBridge implements LanguageServiceBridge {
        private LspProjectContext lastContext;
        private String lastQuery;

        @Override
        public BaselineServerDescription describeServer(final LspProjectContext context) {
            throw new UnsupportedOperationException();
        }

        @Override
        public BaselineDocumentAnalysis analyzeDocument(
                final LspProjectContext context, final String documentUri, final String text) {
            throw new UnsupportedOperationException();
        }

        @Override
        public BaselineCompletion completion(
                final LspProjectContext context,
                final String documentUri,
                final String text,
                final int line,
                final int character) {
            throw new UnsupportedOperationException();
        }

        @Override
        public BaselineHover hover(
                final LspProjectContext context,
                final String documentUri,
                final String text,
                final int line,
                final int character) {
            throw new UnsupportedOperationException();
        }

        @Override
        public BaselineDefinition definition(
                final LspProjectContext context,
                final String documentUri,
                final String text,
                final int line,
                final int character) {
            throw new UnsupportedOperationException();
        }

        @Override
        public BaselineReferences references(
                final LspProjectContext context,
                final String documentUri,
                final String text,
                final int line,
                final int character,
                final boolean includeDeclaration) {
            throw new UnsupportedOperationException();
        }

        @Override
        public BaselineDocumentSymbols documentSymbols(
                final LspProjectContext context, final String documentUri, final String text) {
            throw new UnsupportedOperationException();
        }

        @Override
        public BaselineWorkspaceSymbols workspaceSymbols(
                final LspProjectContext context, final String query) {
            lastContext = context;
            lastQuery = query;
            return new BaselineWorkspaceSymbols(
                    List.of(
                            new BaselineWorkspaceSymbol(
                                    "blend",
                                    BaselineDocumentSymbolKind.METHOD,
                                    "",
                                    "Vec",
                                    "file:///tmp/demo.pbs",
                                    0,
                                    0,
                                    0,
                                    5)));
        }

        @Override
        public BaselineSignatureHelp signatureHelp(
                final LspProjectContext context,
                final String documentUri,
                final String text,
                final int line,
                final int character) {
            throw new UnsupportedOperationException();
        }

        @Override
        public BaselineSemanticTokens semanticTokens(
                final LspProjectContext context, final String documentUri, final String text) {
            throw new UnsupportedOperationException();
        }

        @Override
        public p.studio.lsp.messages.BaselinePrepareRename prepareRename(
                final LspProjectContext context,
                final String documentUri,
                final String text,
                final int line,
                final int character) {
            throw new UnsupportedOperationException();
        }

        @Override
        public p.studio.lsp.messages.BaselineRename rename(
                final LspProjectContext context,
                final String documentUri,
                final String text,
                final int line,
                final int character,
                final String newName) {
            throw new UnsupportedOperationException();
        }

        @Override
        public p.studio.lsp.messages.BaselineCodeActions codeActions(
                final LspProjectContext context,
                final String documentUri,
                final String text,
                final java.util.List<p.studio.lsp.messages.BaselineCodeActionDiagnostic>
                        diagnostics) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String onSave(final LspProjectContext context, final String documentUri) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class RecordingMapper implements ProtocolMessageMapper {
        private final List<SymbolInformation> workspaceSymbols = List.of(new SymbolInformation());

        @Override
        public org.eclipse.lsp4j.InitializeResult mapInitializeResult(
                final BaselineServerDescription description) {
            throw new UnsupportedOperationException();
        }

        @Override
        public org.eclipse.lsp4j.PublishDiagnosticsParams mapDiagnostics(
                final String uri, final BaselineDocumentAnalysis analysis) {
            throw new UnsupportedOperationException();
        }

        @Override
        public org.eclipse.lsp4j.PublishDiagnosticsParams emptyDiagnostics(final String uri) {
            throw new UnsupportedOperationException();
        }

        @Override
        public org.eclipse.lsp4j.Hover mapHover(final BaselineHover hover) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<org.eclipse.lsp4j.Location> mapDefinition(final BaselineDefinition definition) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<org.eclipse.lsp4j.Location> mapReferences(final BaselineReferences references) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<org.eclipse.lsp4j.DocumentSymbol> mapDocumentSymbols(
                final BaselineDocumentSymbols symbols) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<SymbolInformation> mapWorkspaceSymbols(final BaselineWorkspaceSymbols symbols) {
            return workspaceSymbols;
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
        public org.eclipse.lsp4j.SignatureHelp mapSignatureHelp(
                final BaselineSignatureHelp signatureHelp) {
            throw new UnsupportedOperationException();
        }

        @Override
        public org.eclipse.lsp4j.SemanticTokens mapSemanticTokens(
                final BaselineSemanticTokens semanticTokens) {
            throw new UnsupportedOperationException();
        }

        @Override
        public org.eclipse.lsp4j.MessageParams mapInfoMessage(final String message) {
            throw new UnsupportedOperationException();
        }

        @Override
        public org.eclipse.lsp4j.MessageParams mapErrorMessage(final String message) {
            throw new UnsupportedOperationException();
        }

        @Override
        public org.eclipse.lsp4j.MessageParams mapWarningMessage(final String message) {
            throw new UnsupportedOperationException();
        }
    }
}
