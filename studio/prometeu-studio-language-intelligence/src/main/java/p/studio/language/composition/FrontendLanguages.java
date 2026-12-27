package p.studio.language.composition;

import java.util.Optional;
import p.studio.compiler.models.FrontendSemanticPresentationSpec;
import p.studio.compiler.services.FrontendCallHierarchyProvider;
import p.studio.compiler.services.FrontendCompletionProvider;
import p.studio.compiler.services.FrontendDeclarationProvider;
import p.studio.compiler.services.FrontendDiagnosticProvider;
import p.studio.compiler.services.FrontendDocumentLinksProvider;
import p.studio.compiler.services.FrontendDocumentSymbolsProvider;
import p.studio.compiler.services.FrontendFoldingProvider;
import p.studio.compiler.services.FrontendHighlightProvider;
import p.studio.compiler.services.FrontendHoverProvider;
import p.studio.compiler.services.FrontendLexicalScanner;
import p.studio.compiler.services.FrontendProjectSymbolsProvider;
import p.studio.compiler.services.FrontendQuickFixProvider;
import p.studio.compiler.services.FrontendRenameProvider;
import p.studio.compiler.services.FrontendSignatureHelpProvider;
import p.studio.compiler.services.FrontendStructuralSelectionProvider;
import p.studio.compiler.services.FrontendUsagesProvider;
import p.studio.language.api.LanguageProvider;
import p.studio.language.internal.FrontendLanguageProvider;
import p.studio.language.spi.FrontendDiagnosticRunner;

/** Composes a language capability from a compiler frontend's neutral scanner. */
public final class FrontendLanguages {
    private FrontendLanguages() {}

    public static LanguageProvider provider(String id, FrontendLexicalScanner scanner) {
        return new FrontendLanguageProvider(id, scanner);
    }

    public static LanguageProvider provider(String id, Optional<FrontendLexicalScanner> scanner) {
        return new FrontendLanguageProvider(id, scanner);
    }

    public static LanguageProvider provider(
            String id,
            Optional<FrontendLexicalScanner> scanner,
            Optional<FrontendHighlightProvider> highlighter) {
        return new FrontendLanguageProvider(
                id, scanner, highlighter, FrontendSemanticPresentationSpec.empty());
    }

    public static LanguageProvider provider(
            String id,
            Optional<FrontendLexicalScanner> scanner,
            Optional<FrontendHighlightProvider> highlighter,
            FrontendSemanticPresentationSpec presentation,
            Optional<FrontendDiagnosticProvider> diagnostics) {
        return new FrontendLanguageProvider(id, scanner, highlighter, presentation, diagnostics);
    }

    public static LanguageProvider provider(
            String id,
            Optional<FrontendLexicalScanner> scanner,
            Optional<FrontendHighlightProvider> highlighter,
            FrontendSemanticPresentationSpec presentation,
            Optional<FrontendDiagnosticProvider> diagnostics,
            FrontendDiagnosticRunner runner) {
        return new FrontendLanguageProvider(
                id, scanner, highlighter, presentation, diagnostics, runner);
    }

    public static LanguageProvider provider(
            String id,
            Optional<FrontendLexicalScanner> scanner,
            Optional<FrontendHighlightProvider> highlighter,
            FrontendSemanticPresentationSpec presentation,
            Optional<FrontendDiagnosticProvider> diagnostics,
            FrontendDiagnosticRunner runner,
            Optional<FrontendDeclarationProvider> declarations) {
        return new FrontendLanguageProvider(
                id, scanner, highlighter, presentation, diagnostics, runner, declarations);
    }

    public static LanguageProvider provider(
            String id,
            Optional<FrontendLexicalScanner> scanner,
            Optional<FrontendHighlightProvider> highlighter,
            FrontendSemanticPresentationSpec presentation,
            Optional<FrontendDiagnosticProvider> diagnostics,
            FrontendDiagnosticRunner runner,
            Optional<FrontendDeclarationProvider> declarations,
            Optional<FrontendCompletionProvider> completions) {
        return new FrontendLanguageProvider(
                id,
                scanner,
                highlighter,
                presentation,
                diagnostics,
                runner,
                declarations,
                completions);
    }

    public static LanguageProvider provider(
            String id,
            Optional<FrontendLexicalScanner> scanner,
            Optional<FrontendHighlightProvider> highlighter,
            FrontendSemanticPresentationSpec presentation,
            Optional<FrontendDiagnosticProvider> diagnostics,
            FrontendDiagnosticRunner runner,
            Optional<FrontendDeclarationProvider> declarations,
            Optional<FrontendCompletionProvider> completions,
            Optional<FrontendUsagesProvider> references) {
        return new FrontendLanguageProvider(
                id,
                scanner,
                highlighter,
                presentation,
                diagnostics,
                runner,
                declarations,
                completions,
                references);
    }

    public static LanguageProvider provider(
            String id,
            Optional<FrontendLexicalScanner> scanner,
            Optional<FrontendHighlightProvider> highlighter,
            FrontendSemanticPresentationSpec presentation,
            Optional<FrontendDiagnosticProvider> diagnostics,
            FrontendDiagnosticRunner runner,
            Optional<FrontendDeclarationProvider> declarations,
            Optional<FrontendCompletionProvider> completions,
            Optional<FrontendUsagesProvider> references,
            Optional<FrontendRenameProvider> rename) {
        return new FrontendLanguageProvider(
                id,
                scanner,
                highlighter,
                presentation,
                diagnostics,
                runner,
                declarations,
                completions,
                references,
                rename);
    }

    public static LanguageProvider provider(
            String id,
            Optional<FrontendLexicalScanner> scanner,
            Optional<FrontendHighlightProvider> highlighter,
            FrontendSemanticPresentationSpec presentation) {
        return new FrontendLanguageProvider(id, scanner, highlighter, presentation);
    }

    public static LanguageProvider provider(
            String id,
            Optional<FrontendLexicalScanner> scanner,
            Optional<FrontendHighlightProvider> highlighter,
            FrontendSemanticPresentationSpec presentation,
            Optional<FrontendDiagnosticProvider> diagnostics,
            FrontendDiagnosticRunner runner,
            Optional<FrontendDeclarationProvider> declarations,
            Optional<FrontendCompletionProvider> completions,
            Optional<FrontendUsagesProvider> references,
            Optional<FrontendRenameProvider> rename,
            Optional<FrontendHoverProvider> hover) {
        return new FrontendLanguageProvider(
                        id,
                        scanner,
                        highlighter,
                        presentation,
                        diagnostics,
                        runner,
                        declarations,
                        completions,
                        references,
                        rename)
                .withHover(hover);
    }

    public static LanguageProvider provider(
            String id,
            Optional<FrontendLexicalScanner> scanner,
            Optional<FrontendHighlightProvider> highlighter,
            FrontendSemanticPresentationSpec presentation,
            Optional<FrontendDiagnosticProvider> diagnostics,
            FrontendDiagnosticRunner runner,
            Optional<FrontendDeclarationProvider> declarations,
            Optional<FrontendCompletionProvider> completions,
            Optional<FrontendUsagesProvider> references,
            Optional<FrontendRenameProvider> rename,
            Optional<FrontendHoverProvider> hover,
            Optional<FrontendSignatureHelpProvider> signatureHelp) {
        return new FrontendLanguageProvider(
                        id,
                        scanner,
                        highlighter,
                        presentation,
                        diagnostics,
                        runner,
                        declarations,
                        completions,
                        references,
                        rename)
                .withHover(hover)
                .withSignatureHelp(signatureHelp);
    }

    public static LanguageProvider provider(
            String id,
            Optional<FrontendLexicalScanner> scanner,
            Optional<FrontendHighlightProvider> highlighter,
            FrontendSemanticPresentationSpec presentation,
            Optional<FrontendDiagnosticProvider> diagnostics,
            FrontendDiagnosticRunner runner,
            Optional<FrontendDeclarationProvider> declarations,
            Optional<FrontendCompletionProvider> completions,
            Optional<FrontendUsagesProvider> references,
            Optional<FrontendRenameProvider> rename,
            Optional<FrontendHoverProvider> hover,
            Optional<FrontendSignatureHelpProvider> signatureHelp,
            Optional<FrontendDocumentSymbolsProvider> symbols,
            Optional<FrontendFoldingProvider> folding) {
        return provider(
                id,
                scanner,
                highlighter,
                presentation,
                diagnostics,
                runner,
                declarations,
                completions,
                references,
                rename,
                hover,
                signatureHelp,
                symbols,
                folding,
                Optional.empty());
    }

    public static LanguageProvider provider(
            String id,
            Optional<FrontendLexicalScanner> scanner,
            Optional<FrontendHighlightProvider> highlighter,
            FrontendSemanticPresentationSpec presentation,
            Optional<FrontendDiagnosticProvider> diagnostics,
            FrontendDiagnosticRunner runner,
            Optional<FrontendDeclarationProvider> declarations,
            Optional<FrontendCompletionProvider> completions,
            Optional<FrontendUsagesProvider> references,
            Optional<FrontendRenameProvider> rename,
            Optional<FrontendHoverProvider> hover,
            Optional<FrontendSignatureHelpProvider> signatureHelp,
            Optional<FrontendDocumentSymbolsProvider> symbols,
            Optional<FrontendFoldingProvider> folding,
            Optional<FrontendStructuralSelectionProvider> selection) {
        return provider(
                id,
                scanner,
                highlighter,
                presentation,
                diagnostics,
                runner,
                declarations,
                completions,
                references,
                rename,
                hover,
                signatureHelp,
                symbols,
                folding,
                selection,
                Optional.empty());
    }

    public static LanguageProvider provider(
            String id,
            Optional<FrontendLexicalScanner> scanner,
            Optional<FrontendHighlightProvider> highlighter,
            FrontendSemanticPresentationSpec presentation,
            Optional<FrontendDiagnosticProvider> diagnostics,
            FrontendDiagnosticRunner runner,
            Optional<FrontendDeclarationProvider> declarations,
            Optional<FrontendCompletionProvider> completions,
            Optional<FrontendUsagesProvider> references,
            Optional<FrontendRenameProvider> rename,
            Optional<FrontendHoverProvider> hover,
            Optional<FrontendSignatureHelpProvider> signatureHelp,
            Optional<FrontendDocumentSymbolsProvider> symbols,
            Optional<FrontendFoldingProvider> folding,
            Optional<FrontendStructuralSelectionProvider> selection,
            Optional<FrontendDocumentLinksProvider> documentLinks) {
        return provider(
                id,
                scanner,
                highlighter,
                presentation,
                diagnostics,
                runner,
                declarations,
                completions,
                references,
                rename,
                hover,
                signatureHelp,
                symbols,
                folding,
                selection,
                documentLinks,
                Optional.empty());
    }

    public static LanguageProvider provider(
            String id,
            Optional<FrontendLexicalScanner> scanner,
            Optional<FrontendHighlightProvider> highlighter,
            FrontendSemanticPresentationSpec presentation,
            Optional<FrontendDiagnosticProvider> diagnostics,
            FrontendDiagnosticRunner runner,
            Optional<FrontendDeclarationProvider> declarations,
            Optional<FrontendCompletionProvider> completions,
            Optional<FrontendUsagesProvider> references,
            Optional<FrontendRenameProvider> rename,
            Optional<FrontendHoverProvider> hover,
            Optional<FrontendSignatureHelpProvider> signatureHelp,
            Optional<FrontendDocumentSymbolsProvider> symbols,
            Optional<FrontendFoldingProvider> folding,
            Optional<FrontendStructuralSelectionProvider> selection,
            Optional<FrontendDocumentLinksProvider> documentLinks,
            Optional<FrontendCallHierarchyProvider> callHierarchy) {
        return provider(
                id,
                scanner,
                highlighter,
                presentation,
                diagnostics,
                runner,
                declarations,
                completions,
                references,
                rename,
                hover,
                signatureHelp,
                symbols,
                folding,
                selection,
                documentLinks,
                callHierarchy,
                Optional.empty());
    }

    public static LanguageProvider provider(
            String id,
            Optional<FrontendLexicalScanner> scanner,
            Optional<FrontendHighlightProvider> highlighter,
            FrontendSemanticPresentationSpec presentation,
            Optional<FrontendDiagnosticProvider> diagnostics,
            FrontendDiagnosticRunner runner,
            Optional<FrontendDeclarationProvider> declarations,
            Optional<FrontendCompletionProvider> completions,
            Optional<FrontendUsagesProvider> references,
            Optional<FrontendRenameProvider> rename,
            Optional<FrontendHoverProvider> hover,
            Optional<FrontendSignatureHelpProvider> signatureHelp,
            Optional<FrontendDocumentSymbolsProvider> symbols,
            Optional<FrontendFoldingProvider> folding,
            Optional<FrontendStructuralSelectionProvider> selection,
            Optional<FrontendDocumentLinksProvider> documentLinks,
            Optional<FrontendCallHierarchyProvider> callHierarchy,
            Optional<FrontendProjectSymbolsProvider> projectSymbols) {
        return provider(
                id,
                scanner,
                highlighter,
                presentation,
                diagnostics,
                runner,
                declarations,
                completions,
                references,
                rename,
                hover,
                signatureHelp,
                symbols,
                folding,
                selection,
                documentLinks,
                callHierarchy,
                projectSymbols,
                Optional.empty());
    }

    public static LanguageProvider provider(
            String id,
            Optional<FrontendLexicalScanner> scanner,
            Optional<FrontendHighlightProvider> highlighter,
            FrontendSemanticPresentationSpec presentation,
            Optional<FrontendDiagnosticProvider> diagnostics,
            FrontendDiagnosticRunner runner,
            Optional<FrontendDeclarationProvider> declarations,
            Optional<FrontendCompletionProvider> completions,
            Optional<FrontendUsagesProvider> references,
            Optional<FrontendRenameProvider> rename,
            Optional<FrontendHoverProvider> hover,
            Optional<FrontendSignatureHelpProvider> signatureHelp,
            Optional<FrontendDocumentSymbolsProvider> symbols,
            Optional<FrontendFoldingProvider> folding,
            Optional<FrontendStructuralSelectionProvider> selection,
            Optional<FrontendDocumentLinksProvider> documentLinks,
            Optional<FrontendCallHierarchyProvider> callHierarchy,
            Optional<FrontendProjectSymbolsProvider> projectSymbols,
            Optional<FrontendQuickFixProvider> quickFixes) {
        return new FrontendLanguageProvider(
                        id,
                        scanner,
                        highlighter,
                        presentation,
                        diagnostics,
                        runner,
                        declarations,
                        completions,
                        references,
                        rename)
                .withHover(hover)
                .withSignatureHelp(signatureHelp)
                .withStructure(symbols, folding)
                .withStructuralSelection(selection)
                .withDocumentLinks(documentLinks)
                .withCallHierarchy(callHierarchy)
                .withProjectSymbols(projectSymbols)
                .withQuickFixes(quickFixes);
    }
}
