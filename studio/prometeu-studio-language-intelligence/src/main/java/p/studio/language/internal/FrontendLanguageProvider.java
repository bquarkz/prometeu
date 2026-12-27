package p.studio.language.internal;

import java.util.Optional;
import p.studio.compiler.models.FrontendSemanticPresentationSpec;
import p.studio.compiler.services.FrontendDocumentLinksProvider;
import p.studio.compiler.services.FrontendDocumentSymbolsProvider;
import p.studio.compiler.services.FrontendFoldingProvider;
import p.studio.compiler.services.FrontendHighlightProvider;
import p.studio.compiler.services.FrontendLexicalScanner;
import p.studio.compiler.services.FrontendStructuralSelectionProvider;
import p.studio.language.api.DocumentLinksLanguage;
import p.studio.language.api.DocumentSymbolsLanguage;
import p.studio.language.api.FoldingLanguage;
import p.studio.language.api.HighlightLanguage;
import p.studio.language.api.HighlightTheme;
import p.studio.language.api.LanguageProvider;
import p.studio.language.api.LexicalLanguage;
import p.studio.language.api.StructuralSelectionLanguage;

public final class FrontendLanguageProvider implements LanguageProvider {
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

    public FrontendLanguageProvider(
            String id,
            Optional<FrontendLexicalScanner> scanner,
            Optional<FrontendHighlightProvider> highlighter,
            FrontendSemanticPresentationSpec presentation) {
        this.id = id;
        this.scanner = java.util.Objects.requireNonNull(scanner);
        this.highlighter = java.util.Objects.requireNonNull(highlighter);
        this.presentation = java.util.Objects.requireNonNull(presentation);
    }

    public FrontendLanguageProvider(
            String id,
            Optional<FrontendLexicalScanner> scanner,
            Optional<FrontendHighlightProvider> highlighter,
            FrontendSemanticPresentationSpec presentation,
            Optional<p.studio.compiler.services.FrontendDiagnosticProvider> diagnostics) {
        this(id, scanner, highlighter, presentation);
        this.diagnostics = java.util.Objects.requireNonNull(diagnostics);
    }

    private Optional<p.studio.compiler.services.FrontendCompletionProvider> completions =
            Optional.empty();

    public FrontendLanguageProvider(
            String id,
            Optional<FrontendLexicalScanner> scanner,
            Optional<FrontendHighlightProvider> highlighter,
            FrontendSemanticPresentationSpec presentation,
            Optional<p.studio.compiler.services.FrontendDiagnosticProvider> diagnostics,
            p.studio.language.spi.FrontendDiagnosticRunner runner,
            Optional<p.studio.compiler.services.FrontendDeclarationProvider> declarations,
            Optional<p.studio.compiler.services.FrontendCompletionProvider> completions) {
        this(id, scanner, highlighter, presentation, diagnostics, runner, declarations);
        this.completions = java.util.Objects.requireNonNull(completions);
    }

    @Override
    public Optional<p.studio.language.api.CompletionLanguage> completion() {
        return completions.map(FrontendCompletionLanguage::new);
    }

    private p.studio.language.spi.FrontendDiagnosticRunner runner =
            (provider, input, snapshot, cancelled) -> provider.analyze(input, cancelled);

    public FrontendLanguageProvider(
            String id,
            Optional<FrontendLexicalScanner> scanner,
            Optional<FrontendHighlightProvider> highlighter,
            FrontendSemanticPresentationSpec presentation,
            Optional<p.studio.compiler.services.FrontendDiagnosticProvider> diagnostics,
            p.studio.language.spi.FrontendDiagnosticRunner runner) {
        this(id, scanner, highlighter, presentation, diagnostics);
        this.runner = java.util.Objects.requireNonNull(runner);
    }

    public FrontendLanguageProvider(
            String id,
            Optional<FrontendLexicalScanner> scanner,
            Optional<FrontendHighlightProvider> highlighter,
            FrontendSemanticPresentationSpec presentation,
            Optional<p.studio.compiler.services.FrontendDiagnosticProvider> diagnostics,
            p.studio.language.spi.FrontendDiagnosticRunner runner,
            Optional<p.studio.compiler.services.FrontendDeclarationProvider> declarations) {
        this(id, scanner, highlighter, presentation, diagnostics, runner);
        this.declarations = java.util.Objects.requireNonNull(declarations);
    }

    private Optional<p.studio.compiler.services.FrontendUsagesProvider> references =
            Optional.empty();

    public FrontendLanguageProvider(
            String id,
            Optional<FrontendLexicalScanner> scanner,
            Optional<FrontendHighlightProvider> highlighter,
            FrontendSemanticPresentationSpec presentation,
            Optional<p.studio.compiler.services.FrontendDiagnosticProvider> diagnostics,
            p.studio.language.spi.FrontendDiagnosticRunner runner,
            Optional<p.studio.compiler.services.FrontendDeclarationProvider> declarations,
            Optional<p.studio.compiler.services.FrontendCompletionProvider> completions,
            Optional<p.studio.compiler.services.FrontendUsagesProvider> references) {
        this(
                id,
                scanner,
                highlighter,
                presentation,
                diagnostics,
                runner,
                declarations,
                completions);
        this.references = java.util.Objects.requireNonNull(references);
    }

    private Optional<p.studio.compiler.services.FrontendRenameProvider> rename = Optional.empty();

    public FrontendLanguageProvider(
            String id,
            Optional<FrontendLexicalScanner> scanner,
            Optional<FrontendHighlightProvider> highlighter,
            FrontendSemanticPresentationSpec presentation,
            Optional<p.studio.compiler.services.FrontendDiagnosticProvider> diagnostics,
            p.studio.language.spi.FrontendDiagnosticRunner runner,
            Optional<p.studio.compiler.services.FrontendDeclarationProvider> declarations,
            Optional<p.studio.compiler.services.FrontendCompletionProvider> completions,
            Optional<p.studio.compiler.services.FrontendUsagesProvider> references,
            Optional<p.studio.compiler.services.FrontendRenameProvider> rename) {
        this(
                id,
                scanner,
                highlighter,
                presentation,
                diagnostics,
                runner,
                declarations,
                completions,
                references);
        this.rename = java.util.Objects.requireNonNull(rename);
    }

    private Optional<p.studio.compiler.services.FrontendSignatureHelpProvider> signatureHelp =
            Optional.empty();

    public FrontendLanguageProvider withSignatureHelp(
            Optional<p.studio.compiler.services.FrontendSignatureHelpProvider> provider) {
        this.signatureHelp = java.util.Objects.requireNonNull(provider);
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
        this.hover = java.util.Objects.requireNonNull(provider);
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
