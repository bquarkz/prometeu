package p.studio.compiler;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.messages.FrontendPhaseContext;
import p.studio.compiler.models.FrontendBundledSources;
import p.studio.compiler.models.FrontendSemanticToken;
import p.studio.compiler.pbs.PbsDocumentFormatter;
import p.studio.compiler.pbs.PbsStructureRanges;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.semantics.PbsEditorialCompletionCandidate;
import p.studio.compiler.pbs.semantics.PbsEditorialLocation;
import p.studio.compiler.pbs.semantics.PbsEditorialResolvedSymbol;
import p.studio.compiler.pbs.semantics.PbsEditorialSignatureHelp;
import p.studio.compiler.pbs.semantics.PbsEditorialSupportService;
import p.studio.compiler.services.FrontendCompletionCandidate;
import p.studio.compiler.services.FrontendDefinitionLocation;
import p.studio.compiler.services.FrontendDocumentRequest;
import p.studio.compiler.services.FrontendDocumentSymbol;
import p.studio.compiler.services.FrontendEditorialContext;
import p.studio.compiler.services.FrontendFoldingRange;
import p.studio.compiler.services.FrontendHover;
import p.studio.compiler.services.FrontendLanguageService;
import p.studio.compiler.services.FrontendRenameResult;
import p.studio.compiler.services.FrontendSelectionRange;
import p.studio.compiler.services.FrontendSignatureHelp;
import p.studio.compiler.services.FrontendSourceDocument;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

public final class PbsFrontendLanguageService implements FrontendLanguageService {
    @Override
    public boolean supportsExternalSources() {
        return true;
    }

    @Override
    public Optional<BundledDocument> bundledDocument(
            final FrontendPhaseContext phaseContext,
            final FrontendBundledSources.Family family,
            final List<String> module,
            final String member,
            final DiagnosticSink diagnostics) {
        return sourceService.bundledDocument(phaseContext, family, module, member, diagnostics);
    }

    @Override
    public Optional<FrontendSourceDocument> sourceDocument(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext context,
            final Path path) {
        return sourceService.sourceDocument(request, context, path);
    }

    private final PbsFrontendNavigationService navigationService;
    private final PbsFrontendSymbolService symbolService;
    private final PbsFrontendEditService editService;
    private final PbsFrontendSourceService sourceService = new PbsFrontendSourceService();
    private final PbsEditorialSupportService editorialSupportService;
    private final PbsSemanticTokenProvider semanticTokenProvider;
    private final PbsFrontendCursorService cursorService;

    public PbsFrontendLanguageService() {
        this(new PbsEditorialSupportService(), new PbsSemanticTokenProvider());
    }

    PbsFrontendLanguageService(
            final PbsEditorialSupportService editorialSupportService,
            final PbsSemanticTokenProvider semanticTokenProvider) {
        this.editorialSupportService =
                Objects.requireNonNull(editorialSupportService, "editorialSupportService");
        this.cursorService = new PbsFrontendCursorService(this.editorialSupportService);
        this.navigationService =
                new PbsFrontendNavigationService(this.editorialSupportService, sourceService);
        this.symbolService = new PbsFrontendSymbolService(this.editorialSupportService);
        this.editService = new PbsFrontendEditService(this.editorialSupportService);
        this.semanticTokenProvider =
                Objects.requireNonNull(semanticTokenProvider, "semanticTokenProvider");
    }

    @Override
    public Optional<FrontendEditorialContext> prepareEditorialContext(
            final FrontendPhaseContext phaseContext) {
        return sourceService.prepareEditorialContext(phaseContext);
    }

    @Override
    public Optional<FrontendEditorialContext> prepareEditorialContext(
            final FrontendPhaseContext phaseContext, final FileId fileId) {
        return sourceService.prepareEditorialContext(phaseContext, fileId);
    }

    public List<PbsEditorialCompletionCandidate> completion(
            final String sourceText,
            final PbsAst.File ast,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final FESurfaceContext feSurfaceContext,
            final int offset) {
        return cursorService.completion(
                sourceText, ast, supplementalTopDecls, feSurfaceContext, offset);
    }

    @Override
    public boolean completionSupported() {
        return cursorService.completionSupported();
    }

    @Override
    public List<String> completionTriggerCharacters() {
        return cursorService.completionTriggerCharacters();
    }

    @Override
    public List<FrontendCompletionCandidate> completion(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final int offset) {
        return cursorService.completion(request, editorialContext, offset);
    }

    public Optional<PbsEditorialResolvedSymbol> hover(
            final String sourceText,
            final PbsAst.File ast,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final FESurfaceContext feSurfaceContext,
            final int offset) {
        return cursorService.hover(sourceText, ast, supplementalTopDecls, feSurfaceContext, offset);
    }

    @Override
    public Optional<FrontendHover> hover(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final int offset) {
        return cursorService.hover(request, editorialContext, offset);
    }

    @Override
    public boolean signatureHelpSupported() {
        return cursorService.signatureHelpSupported();
    }

    @Override
    public List<String> signatureHelpTriggerCharacters() {
        return cursorService.signatureHelpTriggerCharacters();
    }

    @Override
    public List<String> signatureHelpRetriggerCharacters() {
        return cursorService.signatureHelpRetriggerCharacters();
    }

    public Optional<PbsEditorialSignatureHelp> signatureHelp(
            final String sourceText,
            final PbsAst.File ast,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final FESurfaceContext feSurfaceContext,
            final int offset) {
        return cursorService.signatureHelp(
                sourceText, ast, supplementalTopDecls, feSurfaceContext, offset);
    }

    @Override
    public FrontendSignatureHelp signatureHelp(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final int offset) {
        return cursorService.signatureHelp(request, editorialContext, offset);
    }

    public List<PbsEditorialLocation> definition(
            final String sourceText,
            final PbsAst.File ast,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final FESurfaceContext feSurfaceContext,
            final int offset) {
        return navigationService.definition(
                sourceText, ast, supplementalTopDecls, feSurfaceContext, offset);
    }

    @Override
    public List<FrontendDefinitionLocation> definition(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final int offset) {
        return navigationService.definition(request, editorialContext, offset);
    }

    @Override
    public List<FrontendDefinitionLocation> references(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final int offset) {
        return navigationService.references(request, editorialContext, offset);
    }

    @Override
    public Optional<List<FrontendDefinitionLocation>> usagesAtDeclaration(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final int offset) {
        return navigationService.usagesAtDeclaration(request, editorialContext, offset);
    }

    @Override
    public List<FrontendDocumentSymbol> documentSymbols(final FrontendDocumentRequest request) {
        return symbolService.documentSymbols(request);
    }

    @Override
    public List<FrontendDocumentSymbol> documentSymbols(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext) {
        return symbolService.documentSymbols(request, editorialContext);
    }

    @Override
    public java.util.Set<Integer> publicDocumentationOffsets(
            final FrontendDocumentRequest request, final FrontendEditorialContext context) {
        return symbolService.publicDocumentationOffsets(request, context);
    }

    @Override
    public Optional<FrontendDefinitionLocation> prepareRename(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final int offset) {
        return editService.prepareRename(request, editorialContext, offset);
    }

    @Override
    public FrontendRenameResult rename(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final int offset,
            final String newName) {
        return editService.rename(request, editorialContext, offset, newName);
    }

    @Override
    public boolean foldingRangesSupported() {
        return true;
    }

    @Override
    public List<FrontendFoldingRange> foldingRanges(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext) {
        return PbsStructureRanges.foldingRanges(
                request == null || request.documentText() == null ? "" : request.documentText());
    }

    @Override
    public boolean selectionRangesSupported() {
        return true;
    }

    @Override
    public List<FrontendSelectionRange> selectionRanges(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final List<Integer> offsets) {
        return PbsStructureRanges.selectionRanges(
                request == null || request.documentText() == null ? "" : request.documentText(),
                offsets);
    }

    @Override
    public boolean formattingSupported() {
        return true;
    }

    @Override
    public Optional<String> formatDocument(final FrontendDocumentRequest request) {
        return Optional.of(
                PbsDocumentFormatter.format(
                        request == null || request.documentText() == null
                                ? ""
                                : request.documentText()));
    }

    @Override
    public p.studio.compiler.services.FrontendAssetRelocation relocateAsset(
            FrontendDocumentRequest request,
            FrontendEditorialContext context,
            int assetId,
            String newAddress) {
        return editService.relocateAsset(request, context, assetId, newAddress);
    }

    @Override
    public List<FrontendSemanticToken> semanticTokens(final FrontendDocumentRequest request) {
        return semanticTokens(request, null);
    }

    @Override
    public List<FrontendSemanticToken> semanticTokens(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext) {
        return semanticTokenProvider.semanticTokens(
                request, editorialContext, editorialSupportService);
    }

    public List<FrontendSemanticToken> semanticTokens(final String documentText) {
        return semanticTokenProvider.tokenize(documentText == null ? "" : documentText);
    }
}
