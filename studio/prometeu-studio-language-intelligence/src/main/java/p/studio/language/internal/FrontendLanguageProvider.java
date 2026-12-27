package p.studio.language.internal;

import java.util.Objects;
import java.util.Optional;
import p.studio.compiler.models.FrontendDocumentLayout;
import p.studio.compiler.models.FrontendSemanticPresentationSpec;
import p.studio.compiler.models.FrontendSpec;
import p.studio.compiler.services.FrontendDocumentLinksProvider;
import p.studio.compiler.services.FrontendDocumentSymbolsProvider;
import p.studio.compiler.services.FrontendFoldingProvider;
import p.studio.compiler.services.FrontendHighlightProvider;
import p.studio.compiler.services.FrontendLexicalScanner;
import p.studio.compiler.services.FrontendProvider;
import p.studio.compiler.services.FrontendStructuralSelectionProvider;
import p.studio.language.api.DocumentLinksLanguage;
import p.studio.language.api.DocumentSymbolsLanguage;
import p.studio.language.api.FoldingLanguage;
import p.studio.language.api.HighlightLanguage;
import p.studio.language.api.HighlightTheme;
import p.studio.language.api.IndentationLanguage;
import p.studio.language.api.LanguageProvider;
import p.studio.language.api.LexicalLanguage;
import p.studio.language.api.StructuralSelectionLanguage;
import p.studio.language.spi.FrontendDiagnosticRunner;

public final class FrontendLanguageProvider implements LanguageProvider {
    private java.util.function.BiFunction<java.util.Locale, String, Optional<String>>
            editorialMessages = (locale, key) -> Optional.empty();

    @Override
    public Optional<String> editorialMessage(java.util.Locale locale, String key) {
        return editorialMessages.apply(locale, key);
    }

    private final String id;
    private final Optional<FrontendLexicalScanner> scanner;
    private final Optional<FrontendHighlightProvider> highlighter;
    private final FrontendSemanticPresentationSpec presentation;
    private Optional<p.studio.compiler.services.FrontendDiagnosticProvider> diagnostics =
            Optional.empty();
    private Optional<p.studio.compiler.services.FrontendDeclarationProvider> declarations =
            Optional.empty();

    public FrontendLanguageProvider(String id, FrontendLexicalScanner scanner) {
        this(id, Optional.of(scanner));
    }

    public FrontendLanguageProvider(String id, Optional<FrontendLexicalScanner> scanner) {
        this(id, scanner, Optional.empty(), FrontendSemanticPresentationSpec.empty());
    }

    public FrontendLanguageProvider(FrontendProvider frontend, FrontendDiagnosticRunner runner) {
        this(frontend, frontend.specification(), runner);
    }

    private FrontendLanguageProvider(
            FrontendProvider frontend,
            FrontendSpec specification,
            FrontendDiagnosticRunner runner) {
        this(
                specification.getLanguageId(),
                frontend.lexicalScanner(),
                frontend.highlightProvider(),
                specification.getSemanticPresentation());
        this.runner = Objects.requireNonNull(runner);
        this.editorialMessages = frontend::editorialMessage;
        diagnostics = Objects.requireNonNull(frontend.diagnosticProvider());
        declarations = Objects.requireNonNull(frontend.declarationProvider());
        completions = Objects.requireNonNull(frontend.completionProvider());
        references = Objects.requireNonNull(frontend.usagesProvider());
        rename = Objects.requireNonNull(frontend.renameProvider());
        withHover(frontend.hoverProvider());
        withSignatureHelp(frontend.signatureHelpProvider());
        withStructure(frontend.documentSymbolsProvider(), frontend.foldingProvider());
        withStructuralSelection(frontend.structuralSelectionProvider());
        withDocumentLinks(frontend.documentLinksProvider());
        withCallHierarchy(frontend.callHierarchyProvider());
        withProjectSymbols(frontend.projectSymbolsProvider());
        withQuickFixes(frontend.quickFixProvider());
        withIndentation(specification.getDocumentLayout());
    }

    private FrontendLanguageProvider(
            String id,
            Optional<FrontendLexicalScanner> scanner,
            Optional<FrontendHighlightProvider> highlighter,
            FrontendSemanticPresentationSpec presentation) {
        this.id = id;
        this.scanner = Objects.requireNonNull(scanner);
        this.highlighter = Objects.requireNonNull(highlighter);
        this.presentation = Objects.requireNonNull(presentation);
    }

    private Optional<p.studio.compiler.services.FrontendCompletionProvider> completions =
            Optional.empty();
    private Optional<p.studio.compiler.services.FrontendUsagesProvider> references =
            Optional.empty();
    private Optional<p.studio.compiler.services.FrontendRenameProvider> rename = Optional.empty();
    private FrontendDiagnosticRunner runner =
            (provider, input, snapshot, cancelled) -> provider.analyze(input, cancelled);

    @Override
    public Optional<p.studio.language.api.CompletionLanguage> completion() {
        return completions.map(FrontendCompletionLanguage::new);
    }

    private Optional<p.studio.compiler.services.FrontendSignatureHelpProvider> signatureHelp =
            Optional.empty();

    public FrontendLanguageProvider withSignatureHelp(
            Optional<p.studio.compiler.services.FrontendSignatureHelpProvider> provider) {
        this.signatureHelp = Objects.requireNonNull(provider);
        return this;
    }

    @Override
    public Optional<p.studio.language.api.SignatureHelpLanguage> signatureHelp() {
        return signatureHelp.map(FrontendSignatureHelpLanguage::new);
    }

    private Optional<p.studio.language.api.QuickFixLanguage> quickFixes = Optional.empty();

    public FrontendLanguageProvider withQuickFixes(
            Optional<p.studio.compiler.services.FrontendQuickFixProvider> provider) {
        quickFixes = provider.map(FrontendQuickFixLanguage::new);
        return this;
    }

    @Override
    public Optional<p.studio.language.api.QuickFixLanguage> quickFixes() {
        return quickFixes;
    }

    private Optional<p.studio.language.api.ProjectSymbolsLanguage> projectSymbols =
            Optional.empty();

    public FrontendLanguageProvider withProjectSymbols(
            Optional<p.studio.compiler.services.FrontendProjectSymbolsProvider> provider) {
        projectSymbols = provider.map(FrontendProjectSymbolsLanguage::new);
        return this;
    }

    @Override
    public Optional<p.studio.language.api.ProjectSymbolsLanguage> projectSymbols() {
        return projectSymbols;
    }

    private Optional<p.studio.language.api.CallHierarchyLanguage> callHierarchy = Optional.empty();

    public FrontendLanguageProvider withCallHierarchy(
            Optional<p.studio.compiler.services.FrontendCallHierarchyProvider> provider) {
        this.callHierarchy = provider.map(FrontendCallHierarchyLanguage::new);
        return this;
    }

    @Override
    public Optional<p.studio.language.api.CallHierarchyLanguage> callHierarchy() {
        return callHierarchy;
    }

    private Optional<DocumentLinksLanguage> documentLinks = Optional.empty();

    public FrontendLanguageProvider withDocumentLinks(
            Optional<FrontendDocumentLinksProvider> provider) {
        this.documentLinks = provider.map(FrontendDocumentLinksLanguage::new);
        return this;
    }

    @Override
    public Optional<DocumentLinksLanguage> documentLinks() {
        return documentLinks;
    }

    private Optional<DocumentSymbolsLanguage> documentSymbols = Optional.empty();
    private Optional<StructuralSelectionLanguage> structuralSelection = Optional.empty();

    public FrontendLanguageProvider withStructuralSelection(
            Optional<FrontendStructuralSelectionProvider> provider) {
        this.structuralSelection = provider.map(FrontendStructureLanguages::selection);
        return this;
    }

    @Override
    public Optional<StructuralSelectionLanguage> structuralSelection() {
        return structuralSelection;
    }

    private Optional<IndentationLanguage> indentation = Optional.empty();

    public FrontendLanguageProvider withIndentation(Optional<FrontendDocumentLayout> layout) {
        indentation = layout.map(FrontendIndentationLanguage::new);
        return this;
    }

    @Override
    public Optional<IndentationLanguage> indentation() {
        return indentation;
    }

    private Optional<FoldingLanguage> folding = Optional.empty();

    public FrontendLanguageProvider withStructure(
            Optional<FrontendDocumentSymbolsProvider> symbols,
            Optional<FrontendFoldingProvider> folds) {
        this.documentSymbols = symbols.map(FrontendStructureLanguages::symbols);
        this.folding = folds.map(FrontendStructureLanguages::folding);
        return this;
    }

    @Override
    public Optional<DocumentSymbolsLanguage> documentSymbols() {
        return documentSymbols;
    }

    @Override
    public Optional<FoldingLanguage> folding() {
        return folding;
    }

    private Optional<p.studio.compiler.services.FrontendHoverProvider> hover = Optional.empty();

    public FrontendLanguageProvider withHover(
            Optional<p.studio.compiler.services.FrontendHoverProvider> provider) {
        this.hover = Objects.requireNonNull(provider);
        return this;
    }

    @Override
    public Optional<p.studio.language.api.HoverLanguage> hover() {
        return hover.map(FrontendHoverLanguage::new);
    }

    @Override
    public Optional<p.studio.language.api.RenameLanguage> rename() {
        return rename.map(provider -> new FrontendRenameLanguage(provider, diagnostics, runner));
    }

    @Override
    public Optional<p.studio.language.api.ReferenceLanguage> references() {
        return references.map(FrontendReferenceLanguage::new);
    }

    @Override
    public Optional<p.studio.language.api.DeclarationLanguage> declaration() {
        return declarations.map(FrontendDeclarationLanguage::new);
    }

    @Override
    public Optional<p.studio.language.api.DiagnosticLanguage> diagnostics() {
        return diagnostics.map(provider -> FrontendDiagnostics.language(provider, runner));
    }

    public java.util.List<HighlightTheme> highlightThemes() {
        return presentation.themes().stream()
                .filter(theme ->
                        theme.tone()
                                != p.studio.compiler.models.FrontendVisualThemeSpec.ThemeTone
                                        .UNSPECIFIED)
                .map(theme -> {
                    var styles =
                            new java.util.HashMap<String, p.studio.language.api.HighlightStyle>();
                    for (var style : theme.tokenStyles())
                        styles.put(
                                style.semanticKey(),
                                new p.studio.language.api.HighlightStyle(
                                        style.foreground(),
                                        style.italic(),
                                        style.bold(),
                                        style.underline()));
                    return new HighlightTheme(
                            theme.themeId(),
                            theme.tone()
                                    == p.studio.compiler.models.FrontendVisualThemeSpec.ThemeTone
                                            .DARK,
                            styles,
                            new p.studio.language.api.HighlightEditorPalette(
                                    theme.editorPalette().baseForeground(),
                                    theme.editorPalette().selectionBackground(),
                                    theme.editorPalette().lineNumberForeground()));
                })
                .toList();
    }

    public Optional<HighlightLanguage> highlight() {
        return highlighter.map(FrontendHighlightLanguage::new);
    }

    public String id() {
        return id;
    }

    public Optional<LexicalLanguage> lexical() {
        return scanner.map(FrontendLexicalLanguage::new);
    }
}
