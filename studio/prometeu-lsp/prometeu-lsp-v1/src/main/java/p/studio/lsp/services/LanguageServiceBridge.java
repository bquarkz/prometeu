package p.studio.lsp.services;

import java.util.List;
import p.studio.lsp.messages.BaselineCallHierarchyItem;
import p.studio.lsp.messages.BaselineCallSite;
import p.studio.lsp.messages.BaselineCodeActionDiagnostic;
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
import p.studio.lsp.messages.DocumentPosition;
import p.studio.lsp.messages.LspProjectContext;

public interface LanguageServiceBridge {
    BaselineServerDescription describeServer(LspProjectContext context);

    BaselineDocumentAnalysis analyzeDocument(
            LspProjectContext context, String documentUri, String text);

    BaselineCompletion completion(
            LspProjectContext context, String documentUri, String text, int line, int character);

    BaselineHover hover(
            LspProjectContext context, String documentUri, String text, int line, int character);

    BaselineDefinition definition(
            LspProjectContext context, String documentUri, String text, int line, int character);

    BaselineReferences references(
            LspProjectContext context,
            String documentUri,
            String text,
            int line,
            int character,
            boolean includeDeclaration);

    BaselineDocumentSymbols documentSymbols(
            LspProjectContext context, String documentUri, String text);

    BaselineWorkspaceSymbols workspaceSymbols(LspProjectContext context, String query);

    BaselinePrepareRename prepareRename(
            LspProjectContext context, String documentUri, String text, int line, int character);

    BaselineRename rename(
            LspProjectContext context,
            String documentUri,
            String text,
            int line,
            int character,
            String newName);

    BaselineSignatureHelp signatureHelp(
            LspProjectContext context, String documentUri, String text, int line, int character);

    BaselineSemanticTokens semanticTokens(
            LspProjectContext context, String documentUri, String text);

    default BaselineDocumentLinks documentLinks(
            LspProjectContext context, String documentUri, String text) {
        return BaselineDocumentLinks.empty();
    }

    default BaselineFoldingRanges foldingRanges(
            LspProjectContext context, String documentUri, String text) {
        return BaselineFoldingRanges.empty();
    }

    default BaselineFormatting formatDocument(
            LspProjectContext context, String documentUri, String text) {
        return BaselineFormatting.empty();
    }

    default BaselineFormatting formatDocument(
            LspProjectContext context,
            String documentUri,
            String text,
            int tabSize,
            boolean insertSpaces) {
        return formatDocument(context, documentUri, text);
    }

    default List<BaselineCallHierarchyItem> prepareCallHierarchy(
            LspProjectContext context, String documentUri, String text, int line, int character) {
        return List.of();
    }

    default List<BaselineCallSite> incomingCalls(
            LspProjectContext context,
            String documentUri,
            String text,
            BaselineCallHierarchyItem target) {
        return List.of();
    }

    default List<BaselineCallSite> outgoingCalls(
            LspProjectContext context,
            String documentUri,
            String text,
            BaselineCallHierarchyItem target) {
        return List.of();
    }

    default BaselineSelectionRanges selectionRanges(
            LspProjectContext context,
            String documentUri,
            String text,
            List<DocumentPosition> positions) {
        return BaselineSelectionRanges.empty();
    }

    BaselineCodeActions codeActions(
            LspProjectContext context,
            String documentUri,
            String text,
            List<BaselineCodeActionDiagnostic> diagnostics);

    String onSave(LspProjectContext context, String documentUri);
}
