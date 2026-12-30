package p.studio.compiler;

import java.nio.file.Path;
import java.util.Optional;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.models.FrontendSpec;
import p.studio.compiler.pbs.PbsArenaBehaviours;
import p.studio.compiler.pbs.PbsArenaRomAuthoring;
import p.studio.compiler.services.FrontendCallHierarchyProvider;
import p.studio.compiler.services.FrontendDocumentLinksProvider;
import p.studio.compiler.services.FrontendDocumentSymbolsProvider;
import p.studio.compiler.services.FrontendFoldingProvider;
import p.studio.compiler.services.FrontendLanguageService;
import p.studio.compiler.services.FrontendPhaseService;
import p.studio.compiler.services.FrontendProvider;
import p.studio.compiler.services.FrontendStructuralSelectionProvider;
import p.studio.compiler.services.PbsFrontendPhaseService;

public final class PbsFrontendProvider implements FrontendProvider {
    @Override
    public Optional<String> editorialMessage(java.util.Locale locale, String key) {
        try {
            return Optional.of(
                    java.util.ResourceBundle.getBundle(
                                    "p.studio.compiler.editorial",
                                    locale,
                                    java.util.ResourceBundle.Control.getNoFallbackControl(
                                            java.util.ResourceBundle.Control.FORMAT_PROPERTIES))
                            .getString(key));
        } catch (java.util.MissingResourceException absent) {
            return Optional.empty();
        }
    }

    @Override
    public void publishProject(java.nio.file.Path project, java.nio.file.Path destination)
            throws java.io.IOException {
        p.studio.compiler.pbs.PbsProjectPackage.publish(project, destination);
    }

    @Override
    public void publishProject(
            java.nio.file.Path project,
            java.nio.file.Path destination,
            java.util.List<java.nio.file.Path> sourceRoots)
            throws java.io.IOException {
        p.studio.compiler.pbs.PbsProjectPackage.publish(project, destination, sourceRoots);
    }

    @Override
    public java.util.Optional<p.studio.compiler.services.FrontendAuthoringResources>
            authoringResources(
                    java.nio.file.Path project,
                    java.util.List<java.nio.file.Path> dependencies,
                    int stdlib) {
        return java.util.Optional.of(
                new p.studio.compiler.pbs.PbsAuthoringResources(project, dependencies, stdlib));
    }

    @Override
    public java.util.Optional<p.studio.compiler.services.FrontendAuthoringResources>
            authoringResources(
                    java.nio.file.Path project,
                    java.util.List<java.nio.file.Path> dependencies,
                    int stdlib,
                    java.util.Map<java.nio.file.Path, java.util.List<java.nio.file.Path>> roots) {
        return java.util.Optional.of(
                new p.studio.compiler.pbs.PbsAuthoringResources(
                        project, dependencies, stdlib, roots));
    }

    private final FrontendPhaseService compiler;
    private final PbsFrontendLanguageService languageService;
    private final PbsArenaBehaviours arenaBehaviours = new PbsArenaBehaviours();
    private final p.studio.compiler.services.FrontendReferenceProvider documentation =
            new p.studio.compiler.pbs.documentation.PbsDocumentation();

    public PbsFrontendProvider() {
        this(new PbsFrontendPhaseService(), new PbsFrontendLanguageService());
    }

    PbsFrontendProvider(final FrontendPhaseService compiler) {
        this(compiler, new PbsFrontendLanguageService());
    }

    PbsFrontendProvider(
            final FrontendPhaseService compiler, final PbsFrontendLanguageService languageService) {
        this.compiler = compiler;
        this.languageService = languageService;
    }

    @Override
    public java.util.List<p.assets.DataModel> dataModels(
            java.util.List<Path> projects, int stdlib, p.studio.AppMode target) {
        return p.studio.compiler.pbs.PbsDataModels.discover(projects, stdlib, target);
    }

    @Override
    public FrontendSpec specification() {
        return PbsDefinitions.PBS;
    }

    @Override
    public FrontendPhaseService compiler() {
        return compiler;
    }

    @Override
    public FESurfaceContext projectAuthoredRom(Path root, FESurfaceContext surface) {
        return new PbsArenaRomAuthoring(root, surface, arenaBehaviours).project();
    }

    @Override
    public FESurfaceContext projectAuthoredRom(
            Path root, FESurfaceContext surface, java.util.Map<Path, String> scenes) {
        return new PbsArenaRomAuthoring(
                        surface,
                        p.studio.core.project.ProjectSceneFiles.captured(
                                root, arenaBehaviours, scenes))
                .project();
    }

    @Override
    public FESurfaceContext projectAuthoredRom(
            Path root,
            FESurfaceContext surface,
            java.util.List<p.studio.compiler.services.FrontendSourceDocument> sources) {
        var schemas = arenaBehaviours.discoverCaptured(sources);
        return new PbsArenaRomAuthoring(
                        surface,
                        p.studio.core.project.ProjectSceneFiles.listWithSchemas(root, schemas))
                .project();
    }

    @Override
    public Optional<p.studio.compiler.services.FrontendDiagnosticProvider> diagnosticProvider() {
        return Optional.of(new PbsFrontendDiagnosticProvider());
    }

    @Override
    public Optional<p.studio.compiler.services.FrontendCompletionProvider> completionProvider() {
        return Optional.of(new PbsFrontendCompletionProvider());
    }

    @Override
    public Optional<p.studio.compiler.services.FrontendSignatureHelpProvider>
            signatureHelpProvider() {
        return Optional.of(new PbsFrontendSignatureHelpProvider());
    }

    @Override
    public Optional<FrontendDocumentSymbolsProvider> documentSymbolsProvider() {
        return Optional.of(PbsFrontendStructure::symbols);
    }

    @Override
    public Optional<p.studio.compiler.services.FrontendQuickFixProvider> quickFixProvider() {
        return Optional.of(new PbsFrontendQuickFixProvider());
    }

    @Override
    public Optional<p.studio.compiler.services.FrontendProjectSymbolsProvider>
            projectSymbolsProvider() {
        return Optional.of(new PbsFrontendProjectSymbolsProvider());
    }

    @Override
    public Optional<FrontendCallHierarchyProvider> callHierarchyProvider() {
        return Optional.of(new PbsFrontendCallHierarchyProvider());
    }

    @Override
    public Optional<FrontendDocumentLinksProvider> documentLinksProvider() {
        return Optional.of(new PbsFrontendDocumentLinksProvider());
    }

    @Override
    public Optional<FrontendStructuralSelectionProvider> structuralSelectionProvider() {
        return Optional.of(PbsFrontendStructure::structuralSelection);
    }

    @Override
    public Optional<FrontendFoldingProvider> foldingProvider() {
        return Optional.of(PbsFrontendStructure::folding);
    }

    @Override
    public Optional<p.studio.compiler.services.FrontendHoverProvider> hoverProvider() {
        return Optional.of(new PbsFrontendHoverProvider());
    }

    @Override
    public Optional<p.studio.compiler.services.FrontendDeclarationProvider> declarationProvider() {
        return Optional.of(new PbsFrontendDeclarationProvider());
    }

    @Override
    public Optional<p.studio.compiler.services.FrontendRenameProvider> renameProvider() {
        return Optional.of(new PbsFrontendRenameProvider());
    }

    @Override
    public Optional<p.studio.compiler.services.FrontendUsagesProvider> usagesProvider() {
        return Optional.of(new PbsFrontendUsagesProvider());
    }

    @Override
    public Optional<p.studio.compiler.services.FrontendHighlightProvider> highlightProvider() {
        return Optional.of(new PbsFrontendHighlightProvider());
    }

    @Override
    public Optional<p.studio.compiler.services.FrontendLexicalScanner> lexicalScanner() {
        return Optional.of(new p.studio.compiler.pbs.lexer.PbsFrontendLexicalScanner());
    }

    @Override
    public Optional<FrontendLanguageService> languageService() {
        return Optional.of(languageService);
    }

    @Override
    public Optional<p.studio.compiler.services.FrontendReferenceProvider> documentation() {
        return Optional.of(documentation);
    }
}
