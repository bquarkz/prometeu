package p.studio.lsp.services.protocol;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.eclipse.lsp4j.*;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.jsonrpc.messages.Either3;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.eclipse.lsp4j.services.LanguageClient;
import org.eclipse.lsp4j.services.TextDocumentService;
import p.studio.lsp.messages.BaselineCallHierarchyItem;
import p.studio.lsp.messages.BaselineCallSite;
import p.studio.lsp.messages.BaselineCodeActionDiagnostic;
import p.studio.lsp.messages.DocumentPosition;
import p.studio.lsp.messages.LspProjectContext;
import p.studio.lsp.services.LanguageServiceBridge;
import p.studio.lsp.services.protocol.mapping.ProtocolMessageMapper;

public final class PrometeuTextDocumentService implements TextDocumentService {
    private final LspProjectContext project;
    private final LanguageServiceBridge languageServiceBridge;
    private final ProtocolMessageMapper protocolMessageMapper;
    private final ConcurrentMap<String, String> documentTextByUri = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Integer> documentVersionByUri = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, CompletableFuture<java.util.Map<String, Object>>>
            analysisByUri = new ConcurrentHashMap<>();
    private volatile LanguageClient client;
    private p.studio.lsp.services.compiler.ExternalSourceRegistry externalSources;
    private String externalConsumer;

    void externalSources(
            p.studio.lsp.services.compiler.ExternalSourceRegistry registry, String consumer) {
        externalSources = registry;
        externalConsumer = consumer;
    }

    private static boolean external(String uri) {
        return uri.startsWith("prometeu-source:");
    }

    private p.studio.lsp.services.compiler.CompilerLanguageServiceBridge compiler() {
        return (p.studio.lsp.services.compiler.CompilerLanguageServiceBridge) languageServiceBridge;
    }

    private static ResponseErrorException refused(String message) {
        return new ResponseErrorException(
                new ResponseError(ResponseErrorCode.InvalidRequest, message, null));
    }

    private void requireExternal(String uri) {
        if (externalSources == null || externalConsumer == null)
            throw refused("External source support was not negotiated.");
        try {
            externalSources.source(externalConsumer, uri);
        } catch (IllegalStateException unavailable) {
            throw refused(unavailable.getMessage());
        }
    }

    private void requireEditable(String uri) {
        if (external(uri)) throw readOnly();
        if (languageServiceBridge
                instanceof p.studio.lsp.services.compiler.CompilerLanguageServiceBridge bridge) {
            final var source =
                    bridge.currentSource(project, java.nio.file.Path.of(java.net.URI.create(uri)));
            if (source.isEmpty() || source.orElseThrow().readOnly()) throw readOnly();
        }
    }

    private static ResponseErrorException readOnly() {
        return new ResponseErrorException(
                new ResponseError(-32010, "Source is not an editable project document.", null));
    }

    private void validateEdit(WorkspaceEdit edit) {
        if (edit == null) return;
        if (edit.getChanges() != null) edit.getChanges().keySet().forEach(this::requireEditable);
        if (edit.getDocumentChanges() != null)
            for (var change : edit.getDocumentChanges()) {
                if (!change.isLeft()) throw refused("File operations are not supported.");
                requireEditable(change.getLeft().getTextDocument().getUri());
            }
    }

    public PrometeuTextDocumentService(
            final LspProjectContext project,
            final LanguageServiceBridge languageServiceBridge,
            final ProtocolMessageMapper protocolMessageMapper) {
        this.project = Objects.requireNonNull(project, "project");
        this.languageServiceBridge =
                Objects.requireNonNull(languageServiceBridge, "languageServiceBridge");
        this.protocolMessageMapper =
                Objects.requireNonNull(protocolMessageMapper, "protocolMessageMapper");
    }

    void connect(final LanguageClient client) {
        this.client = client;
    }

    @Override
    public void didOpen(final DidOpenTextDocumentParams params) {
        final String uri = params.getTextDocument().getUri();
        if (external(uri)) {
            requireExternal(uri);
            externalSources.retain(externalConsumer, uri);
            return;
        }
        String text = params.getTextDocument().getText();
        if (languageServiceBridge
                instanceof p.studio.lsp.services.compiler.CompilerLanguageServiceBridge bridge) {
            final var known =
                    bridge.currentSource(project, java.nio.file.Path.of(java.net.URI.create(uri)));
            if (known.isPresent() && known.orElseThrow().readOnly())
                text = known.orElseThrow().text();
        }
        documentTextByUri.put(uri, text);
        documentVersionByUri.put(uri, params.getTextDocument().getVersion());
        publishAnalysis(uri, text);
    }

    @Override
    public void didChange(final DidChangeTextDocumentParams params) {
        final String uri = params.getTextDocument().getUri();
        requireEditable(uri);
        final String text =
                params.getContentChanges().isEmpty()
                        ? ""
                        : params.getContentChanges().getFirst().getText();
        documentTextByUri.put(uri, text);
        documentVersionByUri.put(uri, params.getTextDocument().getVersion());
        publishAnalysis(uri, text);
    }

    @Override
    public void didClose(final DidCloseTextDocumentParams params) {
        if (external(params.getTextDocument().getUri())) {
            if (externalSources != null)
                externalSources.release(externalConsumer, params.getTextDocument().getUri());
            return;
        }
        documentTextByUri.remove(params.getTextDocument().getUri());
        documentVersionByUri.remove(params.getTextDocument().getUri());
        analysisByUri.remove(params.getTextDocument().getUri());
        final LanguageClient currentClient = client;
        if (currentClient == null) {
            return;
        }
        currentClient.publishDiagnostics(
                protocolMessageMapper.emptyDiagnostics(params.getTextDocument().getUri()));
    }

    @Override
    public void didSave(final DidSaveTextDocumentParams params) {
        requireEditable(params.getTextDocument().getUri());
        final LanguageClient currentClient = client;
        if (currentClient == null) {
            return;
        }
        currentClient.logMessage(
                protocolMessageMapper.mapInfoMessage(
                        languageServiceBridge.onSave(project, params.getTextDocument().getUri())));
    }

    @Override
    public CompletableFuture<Either<List<CompletionItem>, CompletionList>> completion(
            final CompletionParams params) {
        final String uri = params.getTextDocument().getUri();
        if (external(uri)) return CompletableFuture.completedFuture(Either.forLeft(List.of()));
        final String text = documentTextByUri.get(uri);
        return CompletableFuture.completedFuture(
                Either.forRight(
                        protocolMessageMapper.mapCompletion(
                                languageServiceBridge.completion(
                                        project,
                                        uri,
                                        text,
                                        params.getPosition().getLine(),
                                        params.getPosition().getCharacter()))));
    }

    @Override
    public CompletableFuture<Hover> hover(final HoverParams params) {
        final String uri = params.getTextDocument().getUri();
        if (external(uri)) requireExternal(uri);
        if (external(uri))
            return CompletableFuture.completedFuture(
                    protocolMessageMapper.mapHover(
                            compiler()
                                    .externalHover(
                                            project,
                                            uri,
                                            params.getPosition().getLine(),
                                            params.getPosition().getCharacter(),
                                            externalSources,
                                            externalConsumer)));
        final String text = documentTextByUri.get(uri);
        return CompletableFuture.completedFuture(
                protocolMessageMapper.mapHover(
                        languageServiceBridge.hover(
                                project,
                                uri,
                                text,
                                params.getPosition().getLine(),
                                params.getPosition().getCharacter())));
    }

    @Override
    public CompletableFuture<Either<List<? extends Location>, List<? extends LocationLink>>>
            definition(final DefinitionParams params) {
        final String uri = params.getTextDocument().getUri();
        if (external(uri)) requireExternal(uri);
        if (externalSources != null)
            return CompletableFuture.completedFuture(
                    Either.forLeft(
                            protocolMessageMapper.mapDefinition(
                                    compiler()
                                            .navigation(
                                                    project,
                                                    uri,
                                                    documentTextByUri.get(uri),
                                                    params.getPosition().getLine(),
                                                    params.getPosition().getCharacter(),
                                                    externalSources,
                                                    externalConsumer))));
        final String text = documentTextByUri.get(uri);
        final List<Location> locations =
                protocolMessageMapper.mapDefinition(
                        languageServiceBridge.definition(
                                project,
                                uri,
                                text,
                                params.getPosition().getLine(),
                                params.getPosition().getCharacter()));
        return CompletableFuture.completedFuture(Either.forLeft(locations));
    }

    @Override
    public CompletableFuture<List<? extends Location>> references(final ReferenceParams params) {
        final String uri = params.getTextDocument().getUri();
        if (external(uri)) return CompletableFuture.completedFuture(List.of());
        final String text = documentTextByUri.get(uri);
        final boolean includeDeclaration =
                params.getContext() != null
                        && Boolean.TRUE.equals(params.getContext().isIncludeDeclaration());
        return CompletableFuture.completedFuture(
                protocolMessageMapper.mapReferences(
                        languageServiceBridge.references(
                                project,
                                uri,
                                text,
                                params.getPosition().getLine(),
                                params.getPosition().getCharacter(),
                                includeDeclaration)));
    }

    @Override
    public CompletableFuture<Either3<Range, PrepareRenameResult, PrepareRenameDefaultBehavior>>
            prepareRename(final PrepareRenameParams params) {
        final String uri = params.getTextDocument().getUri();
        requireEditable(uri);
        final String text = documentTextByUri.get(uri);
        return CompletableFuture.completedFuture(
                protocolMessageMapper.mapPrepareRename(
                        languageServiceBridge.prepareRename(
                                project,
                                uri,
                                text,
                                params.getPosition().getLine(),
                                params.getPosition().getCharacter())));
    }

    @Override
    public CompletableFuture<WorkspaceEdit> rename(final RenameParams params) {
        final String uri = params.getTextDocument().getUri();
        requireEditable(uri);
        final String text = documentTextByUri.get(uri);
        final var result =
                languageServiceBridge.rename(
                        project,
                        uri,
                        text,
                        params.getPosition().getLine(),
                        params.getPosition().getCharacter(),
                        params.getNewName());
        if (!result.applied()) {
            final ResponseError error =
                    new ResponseError(
                            ResponseErrorCode.InvalidRequest,
                            result.message() == null || result.message().isBlank()
                                    ? "not renameable"
                                    : result.message(),
                            null);
            return CompletableFuture.failedFuture(new ResponseErrorException(error));
        }
        final var edit = protocolMessageMapper.mapRename(result);
        validateEdit(edit);
        return CompletableFuture.completedFuture(edit);
    }

    @Override
    public CompletableFuture<List<CallHierarchyItem>> prepareCallHierarchy(
            final CallHierarchyPrepareParams params) {
        final String uri = params.getTextDocument().getUri();
        if (external(uri)) return CompletableFuture.completedFuture(List.of());
        final String text = documentTextByUri.get(uri);
        return CompletableFuture.completedFuture(
                protocolMessageMapper.mapCallHierarchyItems(
                        languageServiceBridge.prepareCallHierarchy(
                                project,
                                uri,
                                text,
                                params.getPosition().getLine(),
                                params.getPosition().getCharacter())));
    }

    @Override
    public CompletableFuture<List<CallHierarchyIncomingCall>> callHierarchyIncomingCalls(
            final CallHierarchyIncomingCallsParams params) {
        return CompletableFuture.completedFuture(
                protocolMessageMapper.mapIncomingCalls(directedCallSites(params.getItem(), true)));
    }

    @Override
    public CompletableFuture<List<CallHierarchyOutgoingCall>> callHierarchyOutgoingCalls(
            final CallHierarchyOutgoingCallsParams params) {
        return CompletableFuture.completedFuture(
                protocolMessageMapper.mapOutgoingCalls(directedCallSites(params.getItem(), false)));
    }

    private List<BaselineCallSite> directedCallSites(
            final CallHierarchyItem item, final boolean incoming) {
        if (item == null
                || item.getUri() == null
                || external(item.getUri())
                || item.getSelectionRange() == null) {
            return List.of();
        }
        final String text = documentTextByUri.get(item.getUri());
        final BaselineCallHierarchyItem target =
                new BaselineCallHierarchyItem(
                        item.getName(),
                        item.getKind() == SymbolKind.Method,
                        item.getUri(),
                        item.getSelectionRange().getStart().getLine(),
                        item.getSelectionRange().getStart().getCharacter(),
                        item.getSelectionRange().getEnd().getLine(),
                        item.getSelectionRange().getEnd().getCharacter());
        return incoming
                ? languageServiceBridge.incomingCalls(project, item.getUri(), text, target)
                : languageServiceBridge.outgoingCalls(project, item.getUri(), text, target);
    }

    @Override
    public CompletableFuture<List<? extends TextEdit>> formatting(
            final DocumentFormattingParams params) {
        final String uri = params.getTextDocument().getUri();
        requireEditable(uri);
        final String text = documentTextByUri.get(uri);
        var options = params.getOptions();
        var width = options == null ? null : options.getNumber("tabSize");
        var insertSpaces = options == null ? null : options.getBoolean("insertSpaces");
        boolean valid =
                width != null
                        && width.intValue() > 0
                        && width.doubleValue() == width.intValue()
                        && insertSpaces != null;
        var formatting =
                valid
                        ? languageServiceBridge.formatDocument(
                                project, uri, text, width.intValue(), insertSpaces)
                        : languageServiceBridge.formatDocument(project, uri, text);
        return CompletableFuture.completedFuture(protocolMessageMapper.mapFormatting(formatting));
    }

    @Override
    public CompletableFuture<List<FoldingRange>> foldingRange(
            final FoldingRangeRequestParams params) {
        final String uri = params.getTextDocument().getUri();
        if (external(uri)) return CompletableFuture.completedFuture(List.of());
        final String text = documentTextByUri.get(uri);
        return CompletableFuture.completedFuture(
                protocolMessageMapper.mapFoldingRanges(
                        languageServiceBridge.foldingRanges(project, uri, text)));
    }

    @Override
    public CompletableFuture<List<SelectionRange>> selectionRange(
            final SelectionRangeParams params) {
        final String uri = params.getTextDocument().getUri();
        if (external(uri)) return CompletableFuture.completedFuture(List.of());
        final String text = documentTextByUri.get(uri);
        final ArrayList<DocumentPosition> positions = new ArrayList<>();
        if (params.getPositions() != null) {
            for (final Position position : params.getPositions()) {
                if (position == null) {
                    continue;
                }
                positions.add(new DocumentPosition(position.getLine(), position.getCharacter()));
            }
        }
        return CompletableFuture.completedFuture(
                protocolMessageMapper.mapSelectionRanges(
                        languageServiceBridge.selectionRanges(project, uri, text, positions)));
    }

    @Override
    public CompletableFuture<List<DocumentLink>> documentLink(final DocumentLinkParams params) {
        final String uri = params.getTextDocument().getUri();
        if (external(uri)) return CompletableFuture.completedFuture(List.of());
        final String text = documentTextByUri.get(uri);
        return CompletableFuture.completedFuture(
                protocolMessageMapper.mapDocumentLinks(
                        languageServiceBridge.documentLinks(project, uri, text)));
    }

    @Override
    public CompletableFuture<List<Either<Command, CodeAction>>> codeAction(
            final CodeActionParams params) {
        requireEditable(params.getTextDocument().getUri());
        if (!quickFixRequested(params.getContext())) {
            return CompletableFuture.completedFuture(List.of());
        }
        final String uri = params.getTextDocument().getUri();
        final String text = documentTextByUri.get(uri);
        final List<Diagnostic> contextDiagnostics =
                params.getContext() == null || params.getContext().getDiagnostics() == null
                        ? List.of()
                        : params.getContext().getDiagnostics();
        final var actions =
                protocolMessageMapper.mapCodeActions(
                        languageServiceBridge.codeActions(
                                project, uri, text, baselineDiagnostics(contextDiagnostics)),
                        contextDiagnostics);
        for (var action : actions) {
            if (action.isLeft()) throw refused("Executable actions are not supported.");
            validateEdit(action.getRight().getEdit());
        }
        return CompletableFuture.completedFuture(actions);
    }

    @Override
    public CompletableFuture<List<Either<SymbolInformation, DocumentSymbol>>> documentSymbol(
            final DocumentSymbolParams params) {
        final String uri = params.getTextDocument().getUri();
        if (external(uri)) return CompletableFuture.completedFuture(List.of());
        final String text = documentTextByUri.get(uri);
        final List<Either<SymbolInformation, DocumentSymbol>> symbols = new ArrayList<>();
        for (final DocumentSymbol symbol :
                protocolMessageMapper.mapDocumentSymbols(
                        languageServiceBridge.documentSymbols(project, uri, text))) {
            symbols.add(Either.forRight(symbol));
        }
        return CompletableFuture.completedFuture(List.copyOf(symbols));
    }

    @Override
    public CompletableFuture<SignatureHelp> signatureHelp(final SignatureHelpParams params) {
        final String uri = params.getTextDocument().getUri();
        if (external(uri)) return CompletableFuture.completedFuture(null);
        final String text = documentTextByUri.get(uri);
        return CompletableFuture.completedFuture(
                protocolMessageMapper.mapSignatureHelp(
                        languageServiceBridge.signatureHelp(
                                project,
                                uri,
                                text,
                                params.getPosition().getLine(),
                                params.getPosition().getCharacter())));
    }

    @Override
    public CompletableFuture<SemanticTokens> semanticTokensFull(final SemanticTokensParams params) {
        final String uri = params.getTextDocument().getUri();
        if (external(uri)) requireExternal(uri);
        if (external(uri))
            return CompletableFuture.completedFuture(
                    protocolMessageMapper.mapSemanticTokens(
                            compiler()
                                    .externalSemanticTokens(
                                            project, uri, externalSources, externalConsumer)));
        final String text = documentTextByUri.getOrDefault(uri, "");
        return CompletableFuture.completedFuture(
                protocolMessageMapper.mapSemanticTokens(
                        languageServiceBridge.semanticTokens(project, uri, text)));
    }

    private static boolean quickFixRequested(final CodeActionContext context) {
        if (context == null || context.getOnly() == null || context.getOnly().isEmpty()) {
            return true;
        }
        for (final String kind : context.getOnly()) {
            if (kind == null || kind.isBlank()) {
                return true;
            }
            if (CodeActionKind.QuickFix.equals(kind)
                    || CodeActionKind.QuickFix.startsWith(kind + ".")) {
                return true;
            }
        }
        return false;
    }

    private static List<BaselineCodeActionDiagnostic> baselineDiagnostics(
            final List<Diagnostic> diagnostics) {
        final ArrayList<BaselineCodeActionDiagnostic> mapped = new ArrayList<>();
        for (final Diagnostic diagnostic : diagnostics) {
            if (diagnostic == null
                    || diagnostic.getRange() == null
                    || diagnostic.getRange().getStart() == null
                    || diagnostic.getRange().getEnd() == null) {
                continue;
            }
            mapped.add(
                    new BaselineCodeActionDiagnostic(
                            diagnosticCode(diagnostic),
                            diagnostic.getRange().getStart().getLine(),
                            diagnostic.getRange().getStart().getCharacter(),
                            diagnostic.getRange().getEnd().getLine(),
                            diagnostic.getRange().getEnd().getCharacter()));
        }
        return List.copyOf(mapped);
    }

    private static String diagnosticCode(final Diagnostic diagnostic) {
        if (diagnostic.getCode() == null) {
            return "";
        }
        if (diagnostic.getCode().isLeft()) {
            return diagnostic.getCode().getLeft() == null ? "" : diagnostic.getCode().getLeft();
        }
        if (diagnostic.getCode().isRight() && diagnostic.getCode().getRight() != null) {
            return diagnostic.getCode().getRight().toString();
        }
        return "";
    }

    private void publishAnalysis(final String uri, final String text) {
        var result = new CompletableFuture<java.util.Map<String, Object>>();
        analysisByUri.put(uri, result);
        var version = documentVersionByUri.get(uri);
        try {
            var analysis = languageServiceBridge.analyzeDocument(project, uri, text);
            var envelope = new java.util.LinkedHashMap<>(analysis.details());
            var document = new java.util.LinkedHashMap<String, Object>();
            if (envelope.get("document") instanceof java.util.Map<?, ?> captured)
                captured.forEach((key, value) -> document.put((String) key, value));
            document.put("uri", uri);
            document.put("version", version);
            envelope.put("document", p.studio.utilities.json.ImmutableJson.object(document));
            result.complete(p.studio.utilities.json.ImmutableJson.object(envelope));
            var current = client;
            if (current != null)
                current.publishDiagnostics(protocolMessageMapper.mapDiagnostics(uri, analysis));
        } catch (RuntimeException failure) {
            result.completeExceptionally(
                    new ResponseErrorException(
                            new ResponseError(
                                    -32603,
                                    "Project analysis failed",
                                    java.util.Map.of("reason", "ANALYSIS_INTERNAL_FAILURE"))));
            var current = client;
            if (current != null)
                current.logMessage(
                        protocolMessageMapper.mapErrorMessage("Project analysis failed"));
        }
    }

    CompletableFuture<java.util.Map<String, Object>> documentAnalysis(
            ExternalSourceLanguageServer.DiagnosticAnalysisRequest request) {
        if (request == null || request.textDocument() == null || request.contentSha256() == null)
            return CompletableFuture.failedFuture(
                    new ResponseErrorException(
                            new ResponseError(
                                    -32602, "Analysis document and digest are required", null)));
        var uri = request.textDocument().getUri();
        var pending = analysisByUri.get(uri);
        if (pending == null) return CompletableFuture.failedFuture(analysisUnavailable());
        return pending.thenApply(result -> {
            if (!documentTextByUri.containsKey(uri)) throw analysisUnavailable();
            var document = (java.util.Map<?, ?>) result.get("document");
            if (analysisByUri.get(uri) != pending
                    || !Objects.equals(
                            documentVersionByUri.get(uri), request.textDocument().getVersion())
                    || document == null
                    || !Objects.equals(document.get("sha256"), request.contentSha256())
                    || !Objects.equals(
                            document.get("version"), request.textDocument().getVersion()))
                throw new ResponseErrorException(
                        new ResponseError(
                                -32020,
                                "Analysis revision mismatch",
                                java.util.Map.of("reason", "ANALYSIS_REVISION_MISMATCH")));
            return result;
        });
    }

    private ResponseErrorException analysisUnavailable() {
        return new ResponseErrorException(
                new ResponseError(
                        -32021,
                        "Analysis result is unavailable",
                        java.util.Map.of("reason", "ANALYSIS_UNAVAILABLE")));
    }

    void clearAnalyses() {
        analysisByUri.clear();
        documentVersionByUri.clear();
        documentTextByUri.clear();
    }
}
