package p.studio.compiler.services;

import p.studio.compiler.models.FrontendSemanticToken;
import p.studio.compiler.models.FrontendBundledSources;
import p.studio.compiler.messages.FrontendPhaseContext;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;

import java.util.List;
import java.util.Optional;

/**
 * Optional frontend-owned editor services.
 */
public interface FrontendLanguageService {
    default boolean supportsExternalSources() { return false; }

    record BundledDocument(FrontendSourceDocument source, FileId fileId) {}

    /** Loads the admitted installed member in an isolated editorial phase. */
    default Optional<BundledDocument> bundledDocument(FrontendPhaseContext phaseContext,
            FrontendBundledSources.Family family, List<String> module, String member, DiagnosticSink diagnostics) {
        return Optional.empty();
    }

    default Optional<FrontendSourceDocument> sourceDocument(
            FrontendDocumentRequest request, FrontendEditorialContext context, java.nio.file.Path path) {
        return Optional.empty();
    }

    default Optional<FrontendEditorialContext> prepareEditorialContext(
            final FrontendPhaseContext phaseContext) {
        return Optional.empty();
    }

    default Optional<FrontendEditorialContext> prepareEditorialContext(
            final FrontendPhaseContext phaseContext,
            final FileId fileId) {
        return Optional.empty();
    }

    default List<FrontendSemanticToken> semanticTokens(final FrontendDocumentRequest request) {
        return List.of();
    }

    default List<FrontendSemanticToken> semanticTokens(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext) {
        return semanticTokens(request);
    }

    default boolean completionSupported() { return false; }

    /** Characters that can trigger completion in addition to an explicit request. */
    default List<String> completionTriggerCharacters() { return List.of(); }

    default List<FrontendCompletionCandidate> completion(
            final FrontendDocumentRequest request,
            final int offset) {
        return List.of();
    }

    default List<FrontendCompletionCandidate> completion(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final int offset) {
        return completion(request, offset);
    }

    default Optional<FrontendHover> hover(
            final FrontendDocumentRequest request,
            final int offset) {
        return Optional.empty();
    }

    default Optional<FrontendHover> hover(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final int offset) {
        return hover(request, offset);
    }

    default boolean signatureHelpSupported() { return false; }

    default List<String> signatureHelpTriggerCharacters() { return List.of(); }

    default List<String> signatureHelpRetriggerCharacters() { return List.of(); }

    default FrontendSignatureHelp signatureHelp(
            final FrontendDocumentRequest request,
            final int offset) {
        return FrontendSignatureHelp.empty();
    }

    default FrontendSignatureHelp signatureHelp(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final int offset) {
        return signatureHelp(request, offset);
    }

    default List<FrontendDefinitionLocation> definition(
            final FrontendDocumentRequest request,
            final int offset) {
        return List.of();
    }

    default List<FrontendDefinitionLocation> definition(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final int offset) {
        return definition(request, offset);
    }

    default List<FrontendDefinitionLocation> references(
            final FrontendDocumentRequest request,
            final int offset) {
        return List.of();
    }

    default List<FrontendDefinitionLocation> references(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final int offset) {
        return references(request, offset);
    }

    /**
     * Finds references when the offset is on a declaration name. An empty optional
     * leaves the gesture to definition lookup; a present empty list denotes a
     * recognized declaration with no usages.
     */
    default Optional<List<FrontendDefinitionLocation>> usagesAtDeclaration(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final int offset) {
        return Optional.empty();
    }

    default List<FrontendDocumentSymbol> documentSymbols(final FrontendDocumentRequest request) {
        return List.of();
    }

    default List<FrontendDocumentSymbol> documentSymbols(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext) {
        return documentSymbols(request);
    }

    /**
     * Byte offsets of authored declaration names exposed by a module for
     * documentation. Interface entries that point to those declarations are
     * excluded. Offsets use the same coordinate system as document symbol
     * selection starts.
     */
    default java.util.Set<Integer> publicDocumentationOffsets(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext) {
        return java.util.Set.of();
    }

    default List<FrontendWorkspaceSymbol> workspaceSymbols(final FrontendWorkspaceRequest request) {
        return List.of();
    }

    default List<FrontendWorkspaceSymbol> workspaceSymbols(
            final FrontendWorkspaceRequest request,
            final FrontendEditorialContext editorialContext) {
        return workspaceSymbols(request);
    }

    default Optional<FrontendDefinitionLocation> prepareRename(
            final FrontendDocumentRequest request,
            final int offset) {
        return Optional.empty();
    }

    default Optional<FrontendDefinitionLocation> prepareRename(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final int offset) {
        return prepareRename(request, offset);
    }

    default FrontendRenameResult rename(
            final FrontendDocumentRequest request,
            final int offset,
            final String newName) {
        return FrontendRenameResult.unsupported();
    }

    default FrontendRenameResult rename(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final int offset,
            final String newName) {
        return rename(request, offset, newName);
    }

    /** Semantic edits initiated by a project resource identity, independent of a text cursor. */
    default FrontendAssetRelocation relocateAsset(FrontendDocumentRequest request, FrontendEditorialContext context,
            int assetId, String newAddress) { return FrontendAssetRelocation.unsupported(); }

    default boolean documentLinksSupported() {
        return false;
    }

    default List<FrontendDocumentLink> documentLinks(final FrontendDocumentRequest request) {
        return List.of();
    }

    default List<FrontendDocumentLink> documentLinks(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext) {
        return documentLinks(request);
    }

    default boolean foldingRangesSupported() {
        return false;
    }

    default List<FrontendFoldingRange> foldingRanges(final FrontendDocumentRequest request) {
        return List.of();
    }

    default List<FrontendFoldingRange> foldingRanges(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext) {
        return foldingRanges(request);
    }

    default boolean selectionRangesSupported() {
        return false;
    }

    default List<FrontendSelectionRange> selectionRanges(
            final FrontendDocumentRequest request,
            final List<Integer> offsets) {
        return List.of();
    }

    default List<FrontendSelectionRange> selectionRanges(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final List<Integer> offsets) {
        return selectionRanges(request, offsets);
    }

    default boolean callHierarchySupported() {
        return false;
    }

    default java.util.List<FrontendCallHierarchyItem> prepareCallHierarchy(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final int offset) {
        return java.util.List.of();
    }

    default java.util.List<FrontendCallSite> incomingCalls(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final FrontendCallHierarchyItem target) {
        return java.util.List.of();
    }

    default java.util.List<FrontendCallSite> outgoingCalls(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final FrontendCallHierarchyItem target) {
        return java.util.List.of();
    }

    default boolean formattingSupported() {
        return false;
    }

    default java.util.Optional<String> formatDocument(final FrontendDocumentRequest request) {
        return java.util.Optional.empty();
    }

    default boolean codeActionsSupported() {
        return false;
    }

    default List<FrontendCodeAction> codeActions(final FrontendDocumentRequest request) {
        return List.of();
    }

    default List<FrontendCodeAction> codeActions(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext) {
        return codeActions(request);
    }
}
