package p.studio.language.api;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

public interface LanguageProvider {
    /** Looks up a raw editor message template for the given locale. */
    default Optional<String> editorialMessage(Locale locale, String key) {
        return Optional.empty();
    }

    String id();

    Optional<LexicalLanguage> lexical();

    default Optional<DiagnosticLanguage> diagnostics() {
        return Optional.empty();
    }

    default List<HighlightTheme> highlightThemes() {
        return List.of();
    }

    default Optional<HighlightLanguage> highlight() {
        return Optional.empty();
    }

    default Optional<CompletionLanguage> completion() {
        return Optional.empty();
    }

    default Optional<RenameLanguage> rename() {
        return Optional.empty();
    }

    default Optional<ReferenceLanguage> references() {
        return Optional.empty();
    }

    default Optional<SignatureHelpLanguage> signatureHelp() {
        return Optional.empty();
    }

    default Optional<HoverLanguage> hover() {
        return Optional.empty();
    }

    default Optional<DeclarationLanguage> declaration() {
        return Optional.empty();
    }

    default Optional<QuickFixLanguage> quickFixes() {
        return Optional.empty();
    }

    default Optional<ProjectSymbolsLanguage> projectSymbols() {
        return Optional.empty();
    }

    default Optional<CallHierarchyLanguage> callHierarchy() {
        return Optional.empty();
    }

    default Optional<DocumentLinksLanguage> documentLinks() {
        return Optional.empty();
    }

    default Optional<DocumentSymbolsLanguage> documentSymbols() {
        return Optional.empty();
    }

    default Optional<StructuralSelectionLanguage> structuralSelection() {
        return Optional.empty();
    }

    default Optional<IndentationLanguage> indentation() {
        return Optional.empty();
    }

    default Optional<FoldingLanguage> folding() {
        return Optional.empty();
    }
}
