// PLAN-17: retained for consultation only; remove when the replacement language service is ready.
package p.studio.app.compiler;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import p.studio.api.project.ProjectSourceReader.Snapshot;
import p.studio.api.session.ProjectLanguageService.EditorPalette;
import p.studio.api.session.ProjectLanguageService.Position;
import p.studio.api.session.ProjectLanguageService.StyledSpan;
import p.studio.api.session.ProjectLanguageService.ThemeTone;
import p.studio.api.session.ProjectLanguageService.TokenStyle;
import p.studio.api.session.ProjectLanguageService.ViewDiagnostic;
import p.studio.api.session.ProjectLanguageService.ViewPresentation;
import p.studio.api.session.ProjectLanguageService.ViewTheme;
import p.studio.compiler.FrontendRegistryService;
import p.studio.lsp.messages.BaselineSemanticToken;
import p.studio.lsp.messages.BaselineVisualTheme;
import p.studio.lsp.services.compiler.CompilerLanguageServiceBridge;
import p.studio.lsp.services.compiler.SourceSemanticTokenRanges;

/** Maps compiler token ranges and provider themes to the Code presentation contract. */
public final class SourceTokenPresentation {
    private static final int INITIAL_LIMIT = 12_000;

    private SourceTokenPresentation() {}

    static Optional<ViewPresentation> initial(Snapshot source, Runnable checkCancelled) {
        return lexical(source.languageId(), source.text(), checkCancelled)
                .filter(view -> !view.spans().isEmpty());
    }

    public static Optional<ViewPresentation> lexical(
            String languageId, String text, Runnable checkCancelled) {
        return FrontendRegistryService.getFrontendSpec(languageId)
                .flatMap(frontend -> {
                    final var presentation = frontend.getSemanticPresentation();
                    if (presentation.isEmpty()) return Optional.empty();
                    final var tokens =
                            frontend.getSemanticTokenProvider()
                                    .initialTokens(text, INITIAL_LIMIT, checkCancelled);
                    final var ranges =
                            SourceSemanticTokenRanges.project(
                                    text, tokens, INITIAL_LIMIT, checkCancelled);
                    checkCancelled.run();
                    return Optional.of(
                            view(
                                    ranges,
                                    List.of(),
                                    false,
                                    CompilerLanguageServiceBridge.visualThemes(presentation),
                                    presentation.defaultThemeId(),
                                    0));
                });
    }

    public static ViewPresentation view(
            List<BaselineSemanticToken> tokens,
            List<ViewDiagnostic> diagnostics,
            boolean diagnosticsAvailable,
            List<BaselineVisualTheme> catalogue,
            String defaultThemeId,
            int bomWidth) {
        final var themes = catalogue.stream().map(SourceTokenPresentation::viewTheme).toList();
        final var styles =
                themes.stream()
                        .filter(theme -> theme.id().equals(defaultThemeId))
                        .findFirst()
                        .map(ViewTheme::stylesBySemanticKey)
                        .orElseGet(Map::of);
        final var spans = new ArrayList<StyledSpan>();
        for (final var token : tokens) {
            final var style = styles.get(token.semanticKey());
            final var start = position(token.line(), token.startCharacter(), bomWidth);
            final var end =
                    position(token.line(), token.startCharacter() + token.length(), bomWidth);
            if (style != null && end.character() > start.character()) {
                spans.add(new StyledSpan(start, end, style, token.semanticKey()));
            }
        }
        return new ViewPresentation(
                spans, diagnostics, diagnosticsAvailable, themes, defaultThemeId);
    }

    private static ViewTheme viewTheme(BaselineVisualTheme theme) {
        final var styles = new HashMap<String, TokenStyle>();
        theme.tokenStyles()
                .forEach(style ->
                        styles.put(
                                style.semanticKey(),
                                new TokenStyle(
                                        style.foreground(),
                                        style.italic(),
                                        style.bold(),
                                        style.underline())));
        final var palette = theme.editorPalette();
        return new ViewTheme(
                theme.themeId(),
                ThemeTone.valueOf(theme.tone().name()),
                new EditorPalette(
                        palette.baseForeground(),
                        palette.selectionBackground(),
                        palette.lineNumberForeground()),
                styles);
    }

    public static Position position(int line, int character, int bomWidth) {
        return new Position(line, line == 0 ? Math.max(0, character - bomWidth) : character);
    }
}
