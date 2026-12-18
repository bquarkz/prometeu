package p.studio.lsp.services.protocol.mapping;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.lsp4j.*;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.jsonrpc.messages.Either3;
import p.studio.lsp.messages.*;

public final class Lsp4jProtocolMessageMapper implements ProtocolMessageMapper {
    @Override
    public InitializeResult mapInitializeResult(final BaselineServerDescription description) {
        final ServerCapabilities capabilities = new ServerCapabilities();

        final TextDocumentSyncOptions syncOptions = new TextDocumentSyncOptions();
        syncOptions.setOpenClose(true);
        syncOptions.setChange(TextDocumentSyncKind.Full);

        final SaveOptions saveOptions = new SaveOptions();
        saveOptions.setIncludeText(true);
        syncOptions.setSave(saveOptions);

        capabilities.setTextDocumentSync(syncOptions);
        capabilities.setHoverProvider(description.hoverSupported());
        if (description.completionSupported()) {
            final CompletionOptions completionOptions = new CompletionOptions();
            completionOptions.setResolveProvider(false);
            completionOptions.setTriggerCharacters(description.completionTriggerCharacters());
            capabilities.setCompletionProvider(completionOptions);
        }
        if (description.signatureHelpSupported()) {
            final SignatureHelpOptions signatureHelpOptions = new SignatureHelpOptions();
            signatureHelpOptions.setTriggerCharacters(description.signatureHelpTriggerCharacters());
            signatureHelpOptions.setRetriggerCharacters(
                    description.signatureHelpRetriggerCharacters());
            capabilities.setSignatureHelpProvider(signatureHelpOptions);
        }
        capabilities.setDefinitionProvider(description.definitionSupported());
        capabilities.setReferencesProvider(description.referencesSupported());
        capabilities.setDocumentSymbolProvider(description.documentSymbolsSupported());
        capabilities.setWorkspaceSymbolProvider(description.workspaceSymbolsSupported());
        if (description.renameSupported()) {
            final RenameOptions renameOptions = new RenameOptions();
            renameOptions.setPrepareProvider(true);
            capabilities.setRenameProvider(renameOptions);
        }
        if (description.codeActionsSupported()) {
            final CodeActionOptions codeActionOptions = new CodeActionOptions();
            codeActionOptions.setResolveProvider(false);
            codeActionOptions.setCodeActionKinds(List.of(CodeActionKind.QuickFix));
            capabilities.setCodeActionProvider(codeActionOptions);
        }
        if (description.documentLinksSupported()) {
            final DocumentLinkOptions documentLinkOptions = new DocumentLinkOptions();
            documentLinkOptions.setResolveProvider(false);
            capabilities.setDocumentLinkProvider(documentLinkOptions);
        }
        if (description.foldingRangesSupported()) {
            capabilities.setFoldingRangeProvider(true);
        }
        if (description.selectionRangesSupported()) {
            capabilities.setSelectionRangeProvider(true);
        }
        if (description.formattingSupported()) {
            capabilities.setDocumentFormattingProvider(true);
        }
        if (description.callHierarchySupported()) {
            capabilities.setCallHierarchyProvider(true);
        }
        final SemanticTokensWithRegistrationOptions semanticTokens =
                new SemanticTokensWithRegistrationOptions();
        semanticTokens.setLegend(
                new SemanticTokensLegend(description.semanticTokenTypes(), List.of()));
        semanticTokens.setFull(true);
        capabilities.setSemanticTokensProvider(semanticTokens);
        capabilities.setExperimental(
                Map.of(
                        "prometeuVisualThemes",
                        Map.of(
                                "frontendLanguageId", description.frontendLanguageId(),
                                "activeVisualThemeId", description.activeVisualThemeId(),
                                "visualThemes",
                                        description.visualThemes().stream()
                                                .map(this::mapVisualThemePayload)
                                                .toList()),
                        "prometeuSemanticHostProjections",
                        Map.of(
                                "frontendLanguageId", description.frontendLanguageId(),
                                "semanticKeys", description.semanticTokenTypes(),
                                "hostProjections",
                                        description.semanticHostProjections().stream()
                                                .map(this::mapSemanticHostProjectionPayload)
                                                .toList())));

        final InitializeResult result = new InitializeResult(capabilities);
        final ServerInfo serverInfo = new ServerInfo();
        serverInfo.setName(description.name());
        serverInfo.setVersion(description.version());
        result.setServerInfo(serverInfo);
        return result;
    }

    @Override
    public PublishDiagnosticsParams mapDiagnostics(
            final String uri, final BaselineDocumentAnalysis analysis) {
        return new PublishDiagnosticsParams(
                uri, analysis.issues().stream().map(this::mapDiagnostic).toList());
    }

    @Override
    public PublishDiagnosticsParams emptyDiagnostics(final String uri) {
        return new PublishDiagnosticsParams(uri, List.of());
    }

    @Override
    public Hover mapHover(final BaselineHover hover) {
        final MarkupContent content = new MarkupContent();
        content.setKind(MarkupKind.MARKDOWN);
        content.setValue(hover.markdown());

        final Hover result = new Hover();
        result.setContents(content);
        return result;
    }

    @Override
    public List<Location> mapDefinition(final BaselineDefinition definition) {
        if (definition == null || definition.locations().isEmpty()) {
            return List.of();
        }
        return mapLocations(definition.locations());
    }

    @Override
    public List<Location> mapReferences(final BaselineReferences references) {
        if (references == null || references.locations().isEmpty()) {
            return List.of();
        }
        return mapLocations(references.locations());
    }

    @Override
    public List<DocumentSymbol> mapDocumentSymbols(final BaselineDocumentSymbols symbols) {
        if (symbols == null || symbols.symbols().isEmpty()) {
            return List.of();
        }
        final ArrayList<DocumentSymbol> mapped = new ArrayList<>();
        for (final BaselineDocumentSymbol symbol : symbols.symbols()) {
            mapped.add(mapDocumentSymbol(symbol, null));
        }
        return List.copyOf(mapped);
    }

    @Override
    public Either3<Range, PrepareRenameResult, PrepareRenameDefaultBehavior> mapPrepareRename(
            final BaselinePrepareRename prepareRename) {
        if (prepareRename == null || prepareRename.placeholder().isEmpty()) {
            return null;
        }
        final BaselineDefinitionLocation location = prepareRename.placeholder().orElseThrow();
        return Either3.forFirst(
                new Range(
                        new Position(location.startLine(), location.startCharacter()),
                        new Position(location.endLine(), location.endCharacter())));
    }

    @Override
    public WorkspaceEdit mapRename(final BaselineRename rename) {
        final WorkspaceEdit edit = new WorkspaceEdit();
        if (rename == null || !rename.applied() || rename.edits().isEmpty()) {
            edit.setChanges(Map.of());
            return edit;
        }
        final LinkedHashMap<String, List<TextEdit>> changes = new LinkedHashMap<>();
        for (final BaselineRenameEdit renameEdit : rename.edits()) {
            changes.computeIfAbsent(renameEdit.uri(), ignored -> new ArrayList<>())
                    .add(
                            new TextEdit(
                                    new Range(
                                            new Position(
                                                    renameEdit.startLine(),
                                                    renameEdit.startCharacter()),
                                            new Position(
                                                    renameEdit.endLine(),
                                                    renameEdit.endCharacter())),
                                    renameEdit.newText()));
        }
        edit.setChanges(changes);
        return edit;
    }

    @Override
    public List<DocumentLink> mapDocumentLinks(final BaselineDocumentLinks links) {
        if (links == null || links.links().isEmpty()) {
            return List.of();
        }
        final ArrayList<DocumentLink> mapped = new ArrayList<>();
        for (final BaselineDocumentLink link : links.links()) {
            final DocumentLink documentLink = new DocumentLink();
            documentLink.setRange(
                    new Range(
                            new Position(link.startLine(), link.startCharacter()),
                            new Position(link.endLine(), link.endCharacter())));
            documentLink.setTarget(link.targetUri());
            mapped.add(documentLink);
        }
        return List.copyOf(mapped);
    }

    @Override
    public List<CallHierarchyItem> mapCallHierarchyItems(
            final List<BaselineCallHierarchyItem> items) {
        if (items == null || items.isEmpty()) {
            return List.of();
        }
        return items.stream().map(this::mapCallHierarchyItem).toList();
    }

    @Override
    public List<CallHierarchyIncomingCall> mapIncomingCalls(final List<BaselineCallSite> calls) {
        if (calls == null || calls.isEmpty()) {
            return List.of();
        }
        return calls.stream()
                .map(call ->
                        new CallHierarchyIncomingCall(
                                mapCallHierarchyItem(call.item()), List.of(callRange(call))))
                .toList();
    }

    @Override
    public List<CallHierarchyOutgoingCall> mapOutgoingCalls(final List<BaselineCallSite> calls) {
        if (calls == null || calls.isEmpty()) {
            return List.of();
        }
        return calls.stream()
                .map(call ->
                        new CallHierarchyOutgoingCall(
                                mapCallHierarchyItem(call.item()), List.of(callRange(call))))
                .toList();
    }

    private CallHierarchyItem mapCallHierarchyItem(final BaselineCallHierarchyItem item) {
        final CallHierarchyItem mapped = new CallHierarchyItem();
        mapped.setName(item.name());
        mapped.setKind(item.method() ? SymbolKind.Method : SymbolKind.Function);
        mapped.setUri(item.uri());
        final Range range =
                new Range(
                        new Position(item.startLine(), item.startCharacter()),
                        new Position(item.endLine(), item.endCharacter()));
        mapped.setRange(range);
        mapped.setSelectionRange(range);
        return mapped;
    }

    private Range callRange(final BaselineCallSite call) {
        return new Range(
                new Position(call.startLine(), call.startCharacter()),
                new Position(call.endLine(), call.endCharacter()));
    }

    @Override
    public List<TextEdit> mapFormatting(final BaselineFormatting formatting) {
        if (formatting == null || formatting.edits().isEmpty()) {
            return List.of();
        }
        final ArrayList<TextEdit> mapped = new ArrayList<>();
        for (final BaselineTextEdit edit : formatting.edits()) {
            mapped.add(
                    new TextEdit(
                            new Range(
                                    new Position(edit.startLine(), edit.startCharacter()),
                                    new Position(edit.endLine(), edit.endCharacter())),
                            edit.newText()));
        }
        return List.copyOf(mapped);
    }

    @Override
    public List<FoldingRange> mapFoldingRanges(final BaselineFoldingRanges ranges) {
        if (ranges == null || ranges.ranges().isEmpty()) {
            return List.of();
        }
        final ArrayList<FoldingRange> mapped = new ArrayList<>();
        for (final BaselineFoldingRange range : ranges.ranges()) {
            final FoldingRange foldingRange = new FoldingRange();
            foldingRange.setStartLine(range.startLine());
            foldingRange.setStartCharacter(range.startCharacter());
            foldingRange.setEndLine(range.endLine());
            foldingRange.setEndCharacter(range.endCharacter());
            mapped.add(foldingRange);
        }
        return List.copyOf(mapped);
    }

    @Override
    public List<SelectionRange> mapSelectionRanges(final BaselineSelectionRanges ranges) {
        if (ranges == null || ranges.ranges().isEmpty()) {
            return List.of();
        }
        final ArrayList<SelectionRange> mapped = new ArrayList<>();
        for (final BaselineSelectionRange range : ranges.ranges()) {
            mapped.add(mapSelectionRange(range));
        }
        return List.copyOf(mapped);
    }

    private SelectionRange mapSelectionRange(final BaselineSelectionRange range) {
        if (range == null) {
            return null;
        }
        final SelectionRange selectionRange = new SelectionRange();
        selectionRange.setRange(
                new Range(
                        new Position(range.startLine(), range.startCharacter()),
                        new Position(range.endLine(), range.endCharacter())));
        selectionRange.setParent(mapSelectionRange(range.parent()));
        return selectionRange;
    }

    @Override
    public List<Either<Command, CodeAction>> mapCodeActions(
            final BaselineCodeActions actions, final List<Diagnostic> contextDiagnostics) {
        if (actions == null || actions.actions().isEmpty()) {
            return List.of();
        }
        final ArrayList<Either<Command, CodeAction>> mapped = new ArrayList<>();
        for (final BaselineCodeAction action : actions.actions()) {
            final Range range =
                    new Range(
                            new Position(action.startLine(), action.startCharacter()),
                            new Position(action.endLine(), action.endCharacter()));
            final TextEdit textEdit = new TextEdit(range, action.newText());
            final WorkspaceEdit edit = new WorkspaceEdit();
            edit.setChanges(Map.of(action.uri(), List.of(textEdit)));
            final CodeAction codeAction = new CodeAction();
            codeAction.setTitle(action.title());
            codeAction.setKind(CodeActionKind.QuickFix);
            codeAction.setEdit(edit);
            codeAction.setDiagnostics(
                    matchingDiagnostics(contextDiagnostics, action.diagnosticCode(), range));
            mapped.add(Either.forRight(codeAction));
        }
        return List.copyOf(mapped);
    }

    @Override
    public List<SymbolInformation> mapWorkspaceSymbols(final BaselineWorkspaceSymbols symbols) {
        if (symbols == null || symbols.symbols().isEmpty()) {
            return List.of();
        }
        final ArrayList<SymbolInformation> mapped = new ArrayList<>();
        for (final BaselineWorkspaceSymbol symbol : symbols.symbols()) {
            final SymbolInformation information = new SymbolInformation();
            information.setName(symbol.name());
            information.setKind(toLspWorkspaceSymbolKind(symbol.kind(), symbol.containerName()));
            information.setContainerName(symbol.containerName());
            information.setLocation(
                    new Location(
                            symbol.uri(),
                            new Range(
                                    new Position(symbol.startLine(), symbol.startCharacter()),
                                    new Position(symbol.endLine(), symbol.endCharacter()))));
            mapped.add(information);
        }
        return List.copyOf(mapped);
    }

    private DocumentSymbol mapDocumentSymbol(
            final BaselineDocumentSymbol symbol, final BaselineDocumentSymbolKind parentKind) {
        final DocumentSymbol mapped = new DocumentSymbol();
        mapped.setName(symbol.name());
        mapped.setDetail(symbol.detail());
        mapped.setKind(toLspSymbolKind(symbol.kind(), parentKind));
        mapped.setRange(
                new Range(
                        new Position(symbol.startLine(), symbol.startCharacter()),
                        new Position(symbol.endLine(), symbol.endCharacter())));
        mapped.setSelectionRange(
                new Range(
                        new Position(symbol.selectionStartLine(), symbol.selectionStartCharacter()),
                        new Position(symbol.selectionEndLine(), symbol.selectionEndCharacter())));
        final ArrayList<DocumentSymbol> children = new ArrayList<>();
        for (final BaselineDocumentSymbol child : symbol.children()) {
            children.add(mapDocumentSymbol(child, symbol.kind()));
        }
        mapped.setChildren(children);
        return mapped;
    }

    private SymbolKind toLspWorkspaceSymbolKind(
            final BaselineDocumentSymbolKind kind, final String containerName) {
        if (containerName != null
                && !containerName.isBlank()
                && (kind == BaselineDocumentSymbolKind.ENUM
                        || kind == BaselineDocumentSymbolKind.ERROR)) {
            return SymbolKind.EnumMember;
        }
        return toLspSymbolKind(kind, null);
    }

    private SymbolKind toLspSymbolKind(
            final BaselineDocumentSymbolKind kind, final BaselineDocumentSymbolKind parentKind) {
        if (parentKind == BaselineDocumentSymbolKind.ENUM
                || parentKind == BaselineDocumentSymbolKind.ERROR) {
            if (kind == BaselineDocumentSymbolKind.ENUM
                    || kind == BaselineDocumentSymbolKind.ERROR) {
                return SymbolKind.EnumMember;
            }
        }
        return switch (kind) {
            case FUNCTION -> SymbolKind.Function;
            case METHOD -> SymbolKind.Method;
            case CONSTRUCTOR -> SymbolKind.Constructor;
            case FIELD -> SymbolKind.Field;
            case STRUCT, BUILTIN_TYPE -> SymbolKind.Struct;
            case SERVICE, HOST -> SymbolKind.Class;
            case CONTRACT, CALLBACK -> SymbolKind.Interface;
            case ENUM, ERROR -> SymbolKind.Enum;
            case GLOBAL, LOCAL, PARAMETER -> SymbolKind.Variable;
            case CONST -> SymbolKind.Constant;
            case KEYWORD -> SymbolKind.Key;
        };
    }

    private List<Location> mapLocations(final List<BaselineDefinitionLocation> locations) {
        return locations.stream()
                .map(location ->
                        new Location(
                                location.uri(),
                                new Range(
                                        new Position(
                                                location.startLine(), location.startCharacter()),
                                        new Position(location.endLine(), location.endCharacter()))))
                .toList();
    }

    @Override
    public CompletionList mapCompletion(final BaselineCompletion completion) {
        final CompletionList list = new CompletionList();
        list.setIsIncomplete(completion.incomplete());
        list.setItems(completion.items().stream().map(this::mapCompletionItem).toList());
        return list;
    }

    @Override
    public SignatureHelp mapSignatureHelp(final BaselineSignatureHelp signatureHelp) {
        final SignatureHelp result = new SignatureHelp();
        result.setActiveSignature(signatureHelp.activeSignature());
        result.setActiveParameter(signatureHelp.activeParameter());
        result.setSignatures(
                signatureHelp.signatures().stream()
                        .map(signature -> {
                            final SignatureInformation information = new SignatureInformation();
                            information.setLabel(signature.label());
                            if (!signature.documentation().isBlank()) {
                                final MarkupContent content = new MarkupContent();
                                content.setKind(MarkupKind.MARKDOWN);
                                content.setValue(signature.documentation());
                                information.setDocumentation(content);
                            }
                            information.setParameters(
                                    signature.parameters().stream()
                                            .map(parameter -> {
                                                final ParameterInformation parameterInformation =
                                                        new ParameterInformation();
                                                parameterInformation.setLabel(parameter);
                                                return parameterInformation;
                                            })
                                            .toList());
                            return information;
                        })
                        .toList());
        return result;
    }

    @Override
    public SemanticTokens mapSemanticTokens(final BaselineSemanticTokens semanticTokens) {
        final List<BaselineSemanticToken> orderedTokens = new ArrayList<>(semanticTokens.tokens());
        orderedTokens.sort(
                Comparator.comparingInt(BaselineSemanticToken::line)
                        .thenComparingInt(BaselineSemanticToken::startCharacter));

        final List<Integer> data = new ArrayList<>();
        int previousLine = 0;
        int previousCharacter = 0;
        for (final BaselineSemanticToken token : orderedTokens) {
            final int deltaLine = token.line() - previousLine;
            final int deltaStart =
                    deltaLine == 0
                            ? token.startCharacter() - previousCharacter
                            : token.startCharacter();
            final int tokenType = semanticTokens.legend().indexOf(token.semanticKey());
            if (tokenType < 0) {
                continue;
            }
            data.add(deltaLine);
            data.add(deltaStart);
            data.add(token.length());
            data.add(tokenType);
            data.add(0);
            previousLine = token.line();
            previousCharacter = token.startCharacter();
        }
        return new SemanticTokens(data);
    }

    @Override
    public MessageParams mapInfoMessage(final String message) {
        return new MessageParams(MessageType.Info, message);
    }

    @Override
    public MessageParams mapErrorMessage(final String message) {
        return new MessageParams(MessageType.Error, message);
    }

    @Override
    public MessageParams mapWarningMessage(String message) {
        return new MessageParams(MessageType.Warning, message);
    }

    private Diagnostic mapDiagnostic(final BaselineDocumentIssue issue) {
        final Diagnostic diagnostic = new Diagnostic();
        diagnostic.setRange(
                new Range(
                        new Position(issue.startLine(), issue.startCharacter()),
                        new Position(issue.endLine(), issue.endCharacter())));
        diagnostic.setSeverity(mapSeverity(issue.severity()));
        diagnostic.setSource(issue.source());
        diagnostic.setMessage(issue.message());
        if (!issue.data().isEmpty()) diagnostic.setData(issue.data());
        if (!issue.code().isBlank()) {
            diagnostic.setCode(Either.forLeft(issue.code()));
        }
        return diagnostic;
    }

    private CompletionItem mapCompletionItem(final BaselineCompletionItem item) {
        final CompletionItem completionItem = new CompletionItem();
        completionItem.setLabel(item.label());
        completionItem.setKind(mapCompletionItemKind(item.kind()));
        if (!item.detail().isBlank()) {
            completionItem.setDetail(item.detail());
        }
        if (!item.documentation().isBlank()) {
            final MarkupContent content = new MarkupContent();
            content.setKind(MarkupKind.MARKDOWN);
            content.setValue(item.documentation());
            completionItem.setDocumentation(content);
        }
        item.textEdit()
                .ifPresent(edit ->
                        completionItem.setTextEdit(
                                Either.forLeft(
                                        new TextEdit(
                                                new Range(
                                                        new Position(
                                                                edit.startLine(),
                                                                edit.startCharacter()),
                                                        new Position(
                                                                edit.endLine(),
                                                                edit.endCharacter())),
                                                edit.newText()))));
        return completionItem;
    }

    private CompletionItemKind mapCompletionItemKind(final BaselineCompletionItemKind kind) {
        return switch (kind) {
            case KEYWORD -> CompletionItemKind.Keyword;
            case VARIABLE -> CompletionItemKind.Variable;
            case FIELD -> CompletionItemKind.Field;
            case FUNCTION -> CompletionItemKind.Function;
            case METHOD -> CompletionItemKind.Method;
            case CONSTRUCTOR -> CompletionItemKind.Constructor;
            case STRUCT, BUILTIN_TYPE -> CompletionItemKind.Struct;
            case SERVICE, HOST, CONTRACT -> CompletionItemKind.Interface;
            case CALLBACK -> CompletionItemKind.Function;
            case ENUM -> CompletionItemKind.Enum;
            case ERROR -> CompletionItemKind.EnumMember;
            case GLOBAL, CONST -> CompletionItemKind.Constant;
            case MODULE -> CompletionItemKind.Module;
        };
    }

    private List<Diagnostic> matchingDiagnostics(
            final List<Diagnostic> contextDiagnostics,
            final String diagnosticCode,
            final Range range) {
        if (contextDiagnostics == null || contextDiagnostics.isEmpty()) {
            return List.of();
        }
        final ArrayList<Diagnostic> matched = new ArrayList<>();
        for (final Diagnostic diagnostic : contextDiagnostics) {
            if (diagnostic == null || diagnostic.getRange() == null) {
                continue;
            }
            if (!diagnosticCode.equals(diagnosticCodeOf(diagnostic))
                    || !sameRange(diagnostic.getRange(), range)) {
                continue;
            }
            matched.add(diagnostic);
        }
        return List.copyOf(matched);
    }

    private String diagnosticCodeOf(final Diagnostic diagnostic) {
        if (diagnostic.getCode() == null) {
            return "";
        }
        if (diagnostic.getCode().isLeft()) {
            return diagnostic.getCode().getLeft() == null
                    ? ""
                    : diagnostic.getCode().getLeft().trim();
        }
        if (diagnostic.getCode().isRight() && diagnostic.getCode().getRight() != null) {
            return diagnostic.getCode().getRight().toString();
        }
        return "";
    }

    private boolean sameRange(final Range left, final Range right) {
        return left.getStart().getLine() == right.getStart().getLine()
                && left.getStart().getCharacter() == right.getStart().getCharacter()
                && left.getEnd().getLine() == right.getEnd().getLine()
                && left.getEnd().getCharacter() == right.getEnd().getCharacter();
    }

    private DiagnosticSeverity mapSeverity(final BaselineIssueSeverity severity) {
        return switch (severity) {
            case INFORMATION -> DiagnosticSeverity.Information;
            case WARNING -> DiagnosticSeverity.Warning;
            case ERROR -> DiagnosticSeverity.Error;
        };
    }

    private Map<String, Object> mapVisualThemePayload(final BaselineVisualTheme theme) {
        final Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("themeId", theme.themeId());
        payload.put("displayName", theme.displayName());
        payload.put("tone", theme.tone().name());
        payload.put(
                "editorPalette",
                Map.of(
                        "baseForeground", theme.editorPalette().baseForeground(),
                        "selectionBackground", theme.editorPalette().selectionBackground(),
                        "activeHighlightBackground",
                                theme.editorPalette().activeHighlightBackground(),
                        "lineNumberForeground", theme.editorPalette().lineNumberForeground(),
                        "statusChipBackground", theme.editorPalette().statusChipBackground(),
                        "statusChipBorder", theme.editorPalette().statusChipBorder(),
                        "statusChipForeground", theme.editorPalette().statusChipForeground()));
        payload.put(
                "tokenStyles",
                theme.tokenStyles().stream()
                        .map(tokenStyle ->
                                Map.of(
                                        "semanticKey", tokenStyle.semanticKey(),
                                        "foreground", tokenStyle.foreground(),
                                        "italic", tokenStyle.italic(),
                                        "bold", tokenStyle.bold(),
                                        "underline", tokenStyle.underline()))
                        .toList());
        return payload;
    }

    private Map<String, Object> mapSemanticHostProjectionPayload(
            final BaselineSemanticHostProjection hostProjection) {
        final Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("hostId", hostProjection.hostId());
        payload.put(
                "tokenProjections",
                hostProjection.tokenProjections().stream()
                        .map(tokenProjection ->
                                Map.of(
                                        "semanticKey", tokenProjection.semanticKey(),
                                        "hostTokenType", tokenProjection.hostTokenType(),
                                        "hostTokenModifiers", tokenProjection.hostTokenModifiers(),
                                        "fallbackTokenType", tokenProjection.fallbackTokenType(),
                                        "fallbackTokenModifiers",
                                                tokenProjection.fallbackTokenModifiers()))
                        .toList());
        return payload;
    }
}
