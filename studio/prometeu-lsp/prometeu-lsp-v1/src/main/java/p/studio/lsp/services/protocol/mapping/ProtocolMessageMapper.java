package p.studio.lsp.services.protocol.mapping;

import java.util.List;
import org.eclipse.lsp4j.CallHierarchyIncomingCall;
import org.eclipse.lsp4j.CallHierarchyItem;
import org.eclipse.lsp4j.CallHierarchyOutgoingCall;
import org.eclipse.lsp4j.CodeAction;
import org.eclipse.lsp4j.Command;
import org.eclipse.lsp4j.CompletionList;
import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.DocumentLink;
import org.eclipse.lsp4j.DocumentSymbol;
import org.eclipse.lsp4j.FoldingRange;
import org.eclipse.lsp4j.Hover;
import org.eclipse.lsp4j.InitializeResult;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.MessageParams;
import org.eclipse.lsp4j.PrepareRenameDefaultBehavior;
import org.eclipse.lsp4j.PrepareRenameResult;
import org.eclipse.lsp4j.PublishDiagnosticsParams;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.SelectionRange;
import org.eclipse.lsp4j.SemanticTokens;
import org.eclipse.lsp4j.SignatureHelp;
import org.eclipse.lsp4j.SymbolInformation;
import org.eclipse.lsp4j.TextEdit;
import org.eclipse.lsp4j.WorkspaceEdit;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.jsonrpc.messages.Either3;
import p.studio.lsp.messages.BaselineCallHierarchyItem;
import p.studio.lsp.messages.BaselineCallSite;
import p.studio.lsp.messages.BaselineCodeActions;
import p.studio.lsp.messages.BaselineCompletion;
import p.studio.lsp.messages.BaselineDefinition;
import p.studio.lsp.messages.BaselineDocumentAnalysis;
import p.studio.lsp.messages.BaselineDocumentLinks;
import p.studio.lsp.messages.BaselineDocumentSymbols;
import p.studio.lsp.messages.BaselineFoldingRanges;
import p.studio.lsp.messages.BaselineFormatting;
import p.studio.lsp.messages.BaselineHover;
import p.studio.lsp.messages.BaselinePrepareRename;
import p.studio.lsp.messages.BaselineReferences;
import p.studio.lsp.messages.BaselineRename;
import p.studio.lsp.messages.BaselineSelectionRanges;
import p.studio.lsp.messages.BaselineSemanticTokens;
import p.studio.lsp.messages.BaselineServerDescription;
import p.studio.lsp.messages.BaselineSignatureHelp;
import p.studio.lsp.messages.BaselineWorkspaceSymbols;

public interface ProtocolMessageMapper {
    InitializeResult mapInitializeResult(BaselineServerDescription description);

    PublishDiagnosticsParams mapDiagnostics(String uri, BaselineDocumentAnalysis analysis);

    PublishDiagnosticsParams emptyDiagnostics(String uri);

    Hover mapHover(BaselineHover hover);

    List<Location> mapDefinition(BaselineDefinition definition);

    List<Location> mapReferences(BaselineReferences references);

    List<DocumentSymbol> mapDocumentSymbols(BaselineDocumentSymbols symbols);

    List<SymbolInformation> mapWorkspaceSymbols(BaselineWorkspaceSymbols symbols);

    Either3<Range, PrepareRenameResult, PrepareRenameDefaultBehavior> mapPrepareRename(
            BaselinePrepareRename prepareRename);

    WorkspaceEdit mapRename(BaselineRename rename);

    List<Either<Command, CodeAction>> mapCodeActions(
            BaselineCodeActions actions, List<Diagnostic> contextDiagnostics);

    default List<DocumentLink> mapDocumentLinks(BaselineDocumentLinks links) {
        return List.of();
    }

    default List<FoldingRange> mapFoldingRanges(BaselineFoldingRanges ranges) {
        return List.of();
    }

    default List<TextEdit> mapFormatting(BaselineFormatting formatting) {
        return List.of();
    }

    default List<CallHierarchyItem> mapCallHierarchyItems(List<BaselineCallHierarchyItem> items) {
        return List.of();
    }

    default List<CallHierarchyIncomingCall> mapIncomingCalls(List<BaselineCallSite> calls) {
        return List.of();
    }

    default List<CallHierarchyOutgoingCall> mapOutgoingCalls(List<BaselineCallSite> calls) {
        return List.of();
    }

    default List<SelectionRange> mapSelectionRanges(BaselineSelectionRanges ranges) {
        return List.of();
    }

    CompletionList mapCompletion(BaselineCompletion completion);

    SignatureHelp mapSignatureHelp(BaselineSignatureHelp signatureHelp);

    SemanticTokens mapSemanticTokens(BaselineSemanticTokens semanticTokens);

    MessageParams mapInfoMessage(String message);

    MessageParams mapErrorMessage(String message);

    MessageParams mapWarningMessage(String message);
}
