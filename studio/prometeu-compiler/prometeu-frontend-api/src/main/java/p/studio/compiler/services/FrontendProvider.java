package p.studio.compiler.services;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import p.assets.DataModel;
import p.studio.AppMode;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.models.FrontendSpec;

public interface FrontendProvider {
    /** Looks up a raw editor message template for the given locale. */
    default Optional<String> editorialMessage(Locale locale, String key) {
        return Optional.empty();
    }

    FrontendSpec specification();

    FrontendPhaseService compiler();

    default FESurfaceContext projectAuthoredRom(Path projectRoot, FESurfaceContext surface) {
        throw new IllegalArgumentException(
                "Frontend "
                        + specification().getLanguageId()
                        + " does not provide a ROM authoring adapter");
    }

    /** Project authoring using only the captured editorial source revisions. */
    default FESurfaceContext projectAuthoredRom(
            Path projectRoot, FESurfaceContext surface, List<FrontendSourceDocument> sources) {
        throw new UnsupportedOperationException("Captured authoring projection is not available");
    }

    /** Project authoring from a fixed set of Scene source documents. */
    default FESurfaceContext projectAuthoredRom(
            Path projectRoot, FESurfaceContext surface, Map<Path, String> scenes) {
        throw new UnsupportedOperationException("Captured Scene projection is not available");
    }

    default List<DataModel> dataModels(List<Path> projects, int stdlib, AppMode target) {
        return List.of();
    }

    default Optional<FrontendDiagnosticProvider> diagnosticProvider() {
        return Optional.empty();
    }

    default Optional<FrontendCompletionProvider> completionProvider() {
        return Optional.empty();
    }

    default Optional<FrontendRenameProvider> renameProvider() {
        return Optional.empty();
    }

    default Optional<FrontendUsagesProvider> usagesProvider() {
        return Optional.empty();
    }

    default Optional<FrontendSignatureHelpProvider> signatureHelpProvider() {
        return Optional.empty();
    }

    default Optional<FrontendHoverProvider> hoverProvider() {
        return Optional.empty();
    }

    default Optional<FrontendDeclarationProvider> declarationProvider() {
        return Optional.empty();
    }

    default Optional<FrontendHighlightProvider> highlightProvider() {
        return Optional.empty();
    }

    default Optional<FrontendLexicalScanner> lexicalScanner() {
        return Optional.empty();
    }

    default Optional<FrontendLanguageService> languageService() {
        return Optional.empty();
    }

    default Optional<FrontendReferenceProvider> documentation() {
        return Optional.empty();
    }

    /** Publish a versioned project directory for consumption by the dependency resolver. */
    default void publishProject(Path project, Path destination) throws IOException {
        throw new UnsupportedOperationException(
                "Frontend " + specification().getLanguageId() + " does not publish projects");
    }

    default void publishProject(Path project, Path destination, List<Path> sourceRoots)
            throws IOException {
        throw new UnsupportedOperationException(
                "Frontend "
                        + specification().getLanguageId()
                        + " does not publish explicit source roots");
    }

    default Optional<FrontendAuthoringResources> authoringResources(
            Path project, List<Path> dependencies, int stdlib) {
        return Optional.empty();
    }

    default Optional<FrontendAuthoringResources> authoringResources(
            Path project, List<Path> dependencies, int stdlib, Map<Path, List<Path>> sourceRoots) {
        return authoringResources(project, dependencies, stdlib);
    }

    default Optional<FrontendDocumentSymbolsProvider> documentSymbolsProvider() {
        return Optional.empty();
    }

    default Optional<FrontendStructuralSelectionProvider> structuralSelectionProvider() {
        return Optional.empty();
    }

    default Optional<FrontendQuickFixProvider> quickFixProvider() {
        return Optional.empty();
    }

    default Optional<FrontendProjectSymbolsProvider> projectSymbolsProvider() {
        return Optional.empty();
    }

    default Optional<FrontendCallHierarchyProvider> callHierarchyProvider() {
        return Optional.empty();
    }

    default Optional<FrontendDocumentLinksProvider> documentLinksProvider() {
        return Optional.empty();
    }

    default Optional<FrontendFoldingProvider> foldingProvider() {
        return Optional.empty();
    }
}
