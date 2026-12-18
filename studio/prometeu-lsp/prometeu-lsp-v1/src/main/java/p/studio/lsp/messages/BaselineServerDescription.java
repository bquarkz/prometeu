package p.studio.lsp.messages;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

public record BaselineServerDescription(
        String name,
        String version,
        String frontendLanguageId,
        boolean hoverSupported,
        boolean completionSupported,
        boolean signatureHelpSupported,
        boolean definitionSupported,
        boolean referencesSupported,
        boolean documentSymbolsSupported,
        boolean workspaceSymbolsSupported,
        boolean renameSupported,
        boolean codeActionsSupported,
        boolean documentLinksSupported,
        boolean foldingRangesSupported,
        boolean selectionRangesSupported,
        boolean formattingSupported,
        boolean callHierarchySupported,
        List<String> semanticTokenTypes,
        List<BaselineSemanticHostProjection> semanticHostProjections,
        List<BaselineVisualTheme> visualThemes,
        String activeVisualThemeId,
        List<String> completionTriggerCharacters,
        List<String> signatureHelpTriggerCharacters,
        List<String> signatureHelpRetriggerCharacters) {

    public BaselineServerDescription(
            String name,
            String version,
            String frontendLanguageId,
            boolean hoverSupported,
            boolean completionSupported,
            boolean signatureHelpSupported,
            boolean definitionSupported,
            boolean referencesSupported,
            boolean documentSymbolsSupported,
            boolean workspaceSymbolsSupported,
            boolean renameSupported,
            boolean codeActionsSupported,
            boolean documentLinksSupported,
            boolean foldingRangesSupported,
            boolean selectionRangesSupported,
            boolean formattingSupported,
            boolean callHierarchySupported,
            List<String> semanticTokenTypes,
            List<BaselineSemanticHostProjection> semanticHostProjections,
            List<BaselineVisualTheme> visualThemes,
            String activeVisualThemeId) {
        this(
                name,
                version,
                frontendLanguageId,
                hoverSupported,
                completionSupported,
                signatureHelpSupported,
                definitionSupported,
                referencesSupported,
                documentSymbolsSupported,
                workspaceSymbolsSupported,
                renameSupported,
                codeActionsSupported,
                documentLinksSupported,
                foldingRangesSupported,
                selectionRangesSupported,
                formattingSupported,
                callHierarchySupported,
                semanticTokenTypes,
                semanticHostProjections,
                visualThemes,
                activeVisualThemeId,
                completionSupported ? List.of(".") : List.of());
    }

    public BaselineServerDescription(
            String name,
            String version,
            String frontendLanguageId,
            boolean hoverSupported,
            boolean completionSupported,
            boolean signatureHelpSupported,
            boolean definitionSupported,
            boolean referencesSupported,
            boolean documentSymbolsSupported,
            boolean workspaceSymbolsSupported,
            boolean renameSupported,
            boolean codeActionsSupported,
            boolean documentLinksSupported,
            boolean foldingRangesSupported,
            boolean selectionRangesSupported,
            boolean formattingSupported,
            boolean callHierarchySupported,
            List<String> semanticTokenTypes,
            List<BaselineSemanticHostProjection> semanticHostProjections,
            List<BaselineVisualTheme> visualThemes,
            String activeVisualThemeId,
            List<String> completionTriggerCharacters) {
        this(
                name,
                version,
                frontendLanguageId,
                hoverSupported,
                completionSupported,
                signatureHelpSupported,
                definitionSupported,
                referencesSupported,
                documentSymbolsSupported,
                workspaceSymbolsSupported,
                renameSupported,
                codeActionsSupported,
                documentLinksSupported,
                foldingRangesSupported,
                selectionRangesSupported,
                formattingSupported,
                callHierarchySupported,
                semanticTokenTypes,
                semanticHostProjections,
                visualThemes,
                activeVisualThemeId,
                completionTriggerCharacters,
                signatureHelpSupported ? List.of("(", ",") : List.of(),
                signatureHelpSupported ? List.of(",") : List.of());
    }

    public BaselineServerDescription {
        name = requireText(name, "name");
        version = requireText(version, "version");
        frontendLanguageId = requireText(frontendLanguageId, "frontendLanguageId");
        semanticTokenTypes =
                List.copyOf(Objects.requireNonNull(semanticTokenTypes, "semanticTokenTypes"));
        semanticHostProjections =
                List.copyOf(
                        Objects.requireNonNull(semanticHostProjections, "semanticHostProjections"));
        visualThemes = List.copyOf(Objects.requireNonNull(visualThemes, "visualThemes"));
        activeVisualThemeId =
                Objects.requireNonNull(activeVisualThemeId, "activeVisualThemeId").trim();
        completionTriggerCharacters = List.copyOf(completionTriggerCharacters);
        signatureHelpTriggerCharacters = List.copyOf(signatureHelpTriggerCharacters);
        signatureHelpRetriggerCharacters = List.copyOf(signatureHelpRetriggerCharacters);
        final var hostIds = new LinkedHashSet<String>();
        for (final BaselineSemanticHostProjection hostProjection : semanticHostProjections) {
            if (!hostIds.add(hostProjection.hostId())) {
                throw new IllegalArgumentException(
                        "duplicate semantic host projection for hostId: "
                                + hostProjection.hostId());
            }
        }
        if (visualThemes.isEmpty()
                ? !activeVisualThemeId.isEmpty()
                : visualThemes.stream()
                        .map(BaselineVisualTheme::themeId)
                        .noneMatch(activeVisualThemeId::equals)) {
            throw new IllegalArgumentException(
                    "activeVisualThemeId must reference one of the declared visual themes");
        }
    }

    private static String requireText(final String value, final String field) {
        final String candidate = Objects.requireNonNull(value, field).trim();
        if (candidate.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return candidate;
    }
}
