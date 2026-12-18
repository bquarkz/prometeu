package p.studio.lsp.services.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import org.eclipse.lsp4j.CompletionItem;
import org.eclipse.lsp4j.CompletionList;
import org.eclipse.lsp4j.CompletionParams;
import org.eclipse.lsp4j.DefinitionParams;
import org.eclipse.lsp4j.DidOpenTextDocumentParams;
import org.eclipse.lsp4j.DocumentSymbol;
import org.eclipse.lsp4j.DocumentSymbolParams;
import org.eclipse.lsp4j.Hover;
import org.eclipse.lsp4j.HoverParams;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.MarkupContent;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.ReferenceContext;
import org.eclipse.lsp4j.ReferenceParams;
import org.eclipse.lsp4j.SignatureHelp;
import org.eclipse.lsp4j.SignatureHelpParams;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.TextDocumentItem;
import org.junit.jupiter.api.Test;
import p.studio.lsp.messages.BaselineCompletion;
import p.studio.lsp.messages.BaselineCompletionItem;
import p.studio.lsp.messages.BaselineCompletionItemKind;
import p.studio.lsp.messages.BaselineDefinition;
import p.studio.lsp.messages.BaselineDefinitionLocation;
import p.studio.lsp.messages.BaselineDocumentAnalysis;
import p.studio.lsp.messages.BaselineDocumentSymbol;
import p.studio.lsp.messages.BaselineDocumentSymbolKind;
import p.studio.lsp.messages.BaselineDocumentSymbols;
import p.studio.lsp.messages.BaselineHover;
import p.studio.lsp.messages.BaselineReferences;
import p.studio.lsp.messages.BaselineSemanticTokens;
import p.studio.lsp.messages.BaselineServerDescription;
import p.studio.lsp.messages.BaselineSignature;
import p.studio.lsp.messages.BaselineSignatureHelp;
import p.studio.lsp.messages.LspProjectContext;
import p.studio.lsp.services.LanguageServiceBridge;
import p.studio.lsp.services.protocol.mapping.ProtocolMessageMapper;

final class PrometeuTextDocumentServiceTest {

    @Test
    void shouldPassOpenDocumentOverlayToCompletionHoverAndSignatureHelp() {
        final var bridge = new RecordingBridge();
        final var mapper = new RecordingMapper();
        final var service =
                new PrometeuTextDocumentService(
                        new LspProjectContext("main", "pbs", Path.of(".")), bridge, mapper);
        final String uri = Path.of("demo.pbs").toUri().toString();
        final String text =
                """
                fn frame() -> void {
                  demo();
                }
                """;

        final var openParams =
                new DidOpenTextDocumentParams(new TextDocumentItem(uri, "pbs", 1, text));
        service.didOpen(openParams);

        final var completion =
                service.completion(
                                new CompletionParams(
                                        new TextDocumentIdentifier(uri), new Position(1, 2)))
                        .join();
        final var completionList = completion.getRight();
        assertSame(mapper.completionList, completionList);
        assertEquals(text, bridge.lastCompletionText);
        assertEquals(1, bridge.lastCompletionLine);
        assertEquals(2, bridge.lastCompletionCharacter);

        final Hover hover =
                service.hover(new HoverParams(new TextDocumentIdentifier(uri), new Position(1, 4)))
                        .join();
        final var hoverContent = (MarkupContent) hover.getContents().getRight();
        assertEquals("hover", hoverContent.getValue());
        assertEquals(text, bridge.lastHoverText);

        final SignatureHelp signatureHelp =
                service.signatureHelp(
                                new SignatureHelpParams(
                                        new TextDocumentIdentifier(uri), new Position(1, 6)))
                        .join();
        assertSame(mapper.signatureHelp, signatureHelp);
        assertEquals(text, bridge.lastSignatureHelpText);
        assertEquals(1, bridge.lastSignatureHelpLine);
        assertEquals(6, bridge.lastSignatureHelpCharacter);
        assertTrue(mapper.mappedSignatureHelp.signatures().getFirst().label().contains("demo"));

        final var definition =
                service.definition(
                                new DefinitionParams(
                                        new TextDocumentIdentifier(uri), new Position(1, 2)))
                        .join();
        assertSame(mapper.definitionLocations, definition.getLeft());
        assertEquals(text, bridge.lastDefinitionText);
        assertEquals(1, bridge.lastDefinitionLine);
        assertEquals(2, bridge.lastDefinitionCharacter);

        final var references =
                service.references(
                                new ReferenceParams(
                                        new TextDocumentIdentifier(uri),
                                        new Position(1, 2),
                                        new ReferenceContext(true)))
                        .join();
        assertSame(mapper.referenceLocations, references);
        assertEquals(text, bridge.lastReferencesText);
        assertEquals(1, bridge.lastReferencesLine);
        assertEquals(2, bridge.lastReferencesCharacter);
        assertTrue(bridge.lastIncludeDeclaration);

        final var documentSymbols =
                service.documentSymbol(new DocumentSymbolParams(new TextDocumentIdentifier(uri)))
                        .join();
        assertEquals(1, documentSymbols.size());
        assertTrue(documentSymbols.getFirst().isRight());
        assertSame(mapper.documentSymbols.getFirst(), documentSymbols.getFirst().getRight());
        assertEquals(text, bridge.lastDocumentSymbolsText);
    }

    private static final class RecordingBridge implements LanguageServiceBridge {
        private String lastCompletionText;
        private int lastCompletionLine;
        private int lastCompletionCharacter;
        private String lastHoverText;
        private String lastDefinitionText;
        private int lastDefinitionLine;
        private int lastDefinitionCharacter;
        private String lastReferencesText;
        private int lastReferencesLine;
        private int lastReferencesCharacter;
        private boolean lastIncludeDeclaration;
        private String lastDocumentSymbolsText;
        private String lastSignatureHelpText;
        private int lastSignatureHelpLine;
        private int lastSignatureHelpCharacter;

        @Override
        public BaselineServerDescription describeServer(final LspProjectContext context) {
            throw new UnsupportedOperationException();
        }

        @Override
        public BaselineDocumentAnalysis analyzeDocument(
                final LspProjectContext context, final String documentUri, final String text) {
            return new BaselineDocumentAnalysis(List.of());
        }

        @Override
        public BaselineCompletion completion(
                final LspProjectContext context,
                final String documentUri,
                final String text,
                final int line,
                final int character) {
            lastCompletionText = text;
            lastCompletionLine = line;
            lastCompletionCharacter = character;
            return new BaselineCompletion(
                    false,
                    List.of(
                            new BaselineCompletionItem(
                                    "demo", BaselineCompletionItemKind.FUNCTION, "", "")));
        }

        @Override
        public BaselineHover hover(
                final LspProjectContext context,
                final String documentUri,
                final String text,
                final int line,
                final int character) {
            lastHoverText = text;
            return new BaselineHover("hover");
        }

        @Override
        public BaselineDefinition definition(
                final LspProjectContext context,
                final String documentUri,
                final String text,
                final int line,
                final int character) {
            lastDefinitionText = text;
            lastDefinitionLine = line;
            lastDefinitionCharacter = character;
            return new BaselineDefinition(
                    List.of(new BaselineDefinitionLocation(documentUri, 0, 0, 0, 6)));
        }

        @Override
        public BaselineReferences references(
                final LspProjectContext context,
                final String documentUri,
                final String text,
                final int line,
                final int character,
                final boolean includeDeclaration) {
            lastReferencesText = text;
            lastReferencesLine = line;
            lastReferencesCharacter = character;
            lastIncludeDeclaration = includeDeclaration;
            return new BaselineReferences(
                    List.of(new BaselineDefinitionLocation(documentUri, 0, 0, 0, 6)));
        }

        @Override
        public BaselineDocumentSymbols documentSymbols(
                final LspProjectContext context, final String documentUri, final String text) {
            lastDocumentSymbolsText = text;
            return new BaselineDocumentSymbols(
                    List.of(
                            new BaselineDocumentSymbol(
                                    "frame",
                                    BaselineDocumentSymbolKind.FUNCTION,
                                    "",
                                    0,
                                    0,
                                    2,
                                    1,
                                    0,
                                    3,
                                    0,
                                    8,
                                    List.of())));
        }

        @Override
        public p.studio.lsp.messages.BaselineWorkspaceSymbols workspaceSymbols(
                final LspProjectContext context, final String query) {
            return p.studio.lsp.messages.BaselineWorkspaceSymbols.empty();
        }

        @Override
        public p.studio.lsp.messages.BaselinePrepareRename prepareRename(
                final LspProjectContext context,
                final String documentUri,
                final String text,
                final int line,
                final int character) {
            return p.studio.lsp.messages.BaselinePrepareRename.none();
        }

        @Override
        public p.studio.lsp.messages.BaselineRename rename(
                final LspProjectContext context,
                final String documentUri,
                final String text,
                final int line,
                final int character,
                final String newName) {
            return p.studio.lsp.messages.BaselineRename.unsupported();
        }

        @Override
        public BaselineSignatureHelp signatureHelp(
                final LspProjectContext context,
                final String documentUri,
                final String text,
                final int line,
                final int character) {
            lastSignatureHelpText = text;
            lastSignatureHelpLine = line;
            lastSignatureHelpCharacter = character;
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
        public String onSave(final LspProjectContext context, final String documentUri) {
            return "saved";
        }
    }

    private static final class RecordingMapper implements ProtocolMessageMapper {
        private final CompletionList completionList =
                new CompletionList(false, List.of(new CompletionItem("demo")));
        private final SignatureHelp signatureHelp = new SignatureHelp();
        private final List<Location> definitionLocations = List.of();
        private final List<Location> referenceLocations = List.of();
        private final List<DocumentSymbol> documentSymbols = List.of(new DocumentSymbol());
        private BaselineSignatureHelp mappedSignatureHelp;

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
        public Hover mapHover(final BaselineHover hover) {
            final var content = new MarkupContent();
            content.setKind("markdown");
            content.setValue(hover.markdown());
            return new Hover(content);
        }

        @Override
        public List<Location> mapDefinition(final BaselineDefinition definition) {
            return definitionLocations;
        }

        @Override
        public List<Location> mapReferences(final BaselineReferences references) {
            return referenceLocations;
        }

        @Override
        public List<DocumentSymbol> mapDocumentSymbols(final BaselineDocumentSymbols symbols) {
            return documentSymbols;
        }

        @Override
        public List<org.eclipse.lsp4j.SymbolInformation> mapWorkspaceSymbols(
                final p.studio.lsp.messages.BaselineWorkspaceSymbols symbols) {
            return List.of();
        }

        @Override
        public org.eclipse.lsp4j.jsonrpc.messages.Either3<
                        org.eclipse.lsp4j.Range,
                        org.eclipse.lsp4j.PrepareRenameResult,
                        org.eclipse.lsp4j.PrepareRenameDefaultBehavior>
                mapPrepareRename(final p.studio.lsp.messages.BaselinePrepareRename prepareRename) {
            return null;
        }

        @Override
        public org.eclipse.lsp4j.WorkspaceEdit mapRename(
                final p.studio.lsp.messages.BaselineRename rename) {
            return new org.eclipse.lsp4j.WorkspaceEdit();
        }

        @Override
        public java.util.List<
                        org.eclipse.lsp4j.jsonrpc.messages.Either<
                                org.eclipse.lsp4j.Command, org.eclipse.lsp4j.CodeAction>>
                mapCodeActions(
                        final p.studio.lsp.messages.BaselineCodeActions actions,
                        final java.util.List<org.eclipse.lsp4j.Diagnostic> contextDiagnostics) {
            return java.util.List.of();
        }

        @Override
        public CompletionList mapCompletion(final BaselineCompletion completion) {
            return completionList;
        }

        @Override
        public SignatureHelp mapSignatureHelp(final BaselineSignatureHelp signatureHelp) {
            this.mappedSignatureHelp = signatureHelp;
            return this.signatureHelp;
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
