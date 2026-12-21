package p.studio.compiler.pbs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import p.studio.compiler.PbsDefinitions;
import p.studio.compiler.models.FrontendSemanticToken;
import p.studio.compiler.models.FrontendTokenStyleSpec;
import p.studio.compiler.models.FrontendVisualThemeSpec;
import p.studio.compiler.models.FrontendVisualThemeSpec.ThemeTone;

final class PbsSemanticPresentationContractTest {

    @Test
    void shouldPublishSemanticPresentationContractThroughFrontendSpec() {
        final var presentation = PbsDefinitions.PBS.getSemanticPresentation();

        assertFalse(presentation.semanticKeys().isEmpty());
        assertEquals(PbsSemanticKind.semanticKeys(), presentation.semanticKeys());
        assertEquals("pbs-default", presentation.defaultThemeId());
        assertEquals(2, presentation.themes().size());
        assertEquals("PBS Default", presentation.defaultTheme().displayName());
        assertEquals(ThemeTone.DARK, presentation.defaultTheme().tone());
        assertEquals("#d9e2ec", presentation.defaultTheme().editorPalette().baseForeground());
        assertEquals(
                "#7fb8ff",
                presentation.defaultTheme().requireTokenStyle("pbs-keyword").foreground());
        assertEquals(
                "#d8b86a",
                presentation.defaultTheme().requireTokenStyle("pbs-string").foreground());
        assertEquals(
                "#ff8cc6",
                presentation.defaultTheme().requireTokenStyle("pbs-number").foreground());
        assertEquals(
                "#7fb8ff",
                presentation.defaultTheme().requireTokenStyle("pbs-literal").foreground());
        assertEquals(
                "#7ee787",
                presentation.defaultTheme().requireTokenStyle("pbs-function").foreground());
        assertEquals(
                "#7ee787",
                presentation.defaultTheme().requireTokenStyle("pbs-method").foreground());
        assertEquals(
                "#7ee787",
                presentation.defaultTheme().requireTokenStyle("pbs-constructor").foreground());
        assertEquals(
                "#56d4dd",
                presentation.defaultTheme().requireTokenStyle("pbs-struct").foreground());
        assertTrue(presentation.defaultTheme().requireTokenStyle("pbs-struct").italic());
        assertEquals(
                "#56d4dd",
                presentation.defaultTheme().requireTokenStyle("pbs-builtin-type").foreground());
        assertFalse(presentation.defaultTheme().requireTokenStyle("pbs-builtin-type").italic());
        assertEquals(
                "#ff8e7a",
                presentation.defaultTheme().requireTokenStyle("pbs-service").foreground());
        assertEquals(
                "#c297ff", presentation.defaultTheme().requireTokenStyle("pbs-asset").foreground());
        assertTrue(presentation.defaultTheme().requireTokenStyle("pbs-comment").italic());
        assertTrue(presentation.hostProjections().isEmpty());
    }

    @Test
    void explicitVariantsKeepTheExistingLegendOrdinalsAndDarkTokenStyles() {
        final var presentation = PbsDefinitions.PBS.getSemanticPresentation();
        final var originalKeys =
                """
                comment string number literal lifecycle keyword operator punctuation function method constructor
                struct contract host builtin-type service asset error enum callback global const implements identifier
                """
                        .strip()
                        .split("\\s+");
        final var additionalKeys =
                List.of(
                        "pbs-local",
                        "pbs-parameter",
                        "pbs-field",
                        "pbs-attribute",
                        "pbs-attribute-argument",
                        "pbs-module");
        final var original = Arrays.stream(originalKeys).map(key -> "pbs-" + key).toList();
        assertEquals(original, presentation.semanticKeys().subList(0, original.size()));
        assertEquals(
                additionalKeys,
                presentation
                        .semanticKeys()
                        .subList(original.size(), presentation.semanticKeys().size()));

        final var dark = presentation.defaultTheme();
        final var light =
                presentation.themes().stream()
                        .filter(theme -> theme.tone() == ThemeTone.LIGHT)
                        .findFirst()
                        .orElseThrow();
        assertEquals("pbs-light", light.themeId());
        assertEquals(
                presentation.semanticKeys(),
                light.tokenStyles().stream().map(FrontendTokenStyleSpec::semanticKey).toList());
        assertEquals(
                List.of(
                        """
                        #8b949e #d8b86a #ff8cc6 #7fb8ff #ff7b72 #7fb8ff #c9d1d9 #8b949e #7ee787 #7ee787 #7ee787
                        #56d4dd #79c0ff #c297ff #56d4dd #ff8e7a #c297ff #ff7b72 #56d4dd #ffb3e6 #f778ba #ffab70 #a5d6ff #d4d4d4
                        """
                                .strip()
                                .split("\\s+")),
                dark.tokenStyles().stream()
                        .limit(original.size())
                        .map(FrontendTokenStyleSpec::foreground)
                        .toList());
        assertEquals(
                List.of("pbs-comment", "pbs-struct", "pbs-global"),
                dark.tokenStyles().stream()
                        .limit(original.size())
                        .filter(FrontendTokenStyleSpec::italic)
                        .map(FrontendTokenStyleSpec::semanticKey)
                        .toList());
        assertEquals(
                List.of(
                        "pbs-lifecycle",
                        "pbs-function",
                        "pbs-constructor",
                        "pbs-service",
                        "pbs-enum",
                        "pbs-const"),
                dark.tokenStyles().stream()
                        .limit(original.size())
                        .filter(FrontendTokenStyleSpec::bold)
                        .map(FrontendTokenStyleSpec::semanticKey)
                        .toList());
        assertEquals(
                List.of("pbs-contract", "pbs-error"),
                dark.tokenStyles().stream()
                        .limit(original.size())
                        .filter(FrontendTokenStyleSpec::underline)
                        .map(FrontendTokenStyleSpec::semanticKey)
                        .toList());
        assertEquals(
                ThemeTone.UNSPECIFIED,
                new FrontendVisualThemeSpec(
                                "legacy", "Legacy", dark.editorPalette(), dark.tokenStyles())
                        .tone());
    }

    @Test
    void shouldCoverTheWholePbsSemanticVocabularyInTheDefaultTheme() {
        final var presentation = PbsDefinitions.PBS.getSemanticPresentation();
        final var defaultTheme = presentation.defaultTheme();

        assertEquals(
                PbsSemanticKind.semanticKeys(),
                defaultTheme.tokenStyles().stream()
                        .map(tokenStyle -> tokenStyle.semanticKey())
                        .toList());
    }

    @Test
    void shouldPublishPbsOwnedSemanticTokenProvider() {
        final List<FrontendSemanticToken> semanticTokens =
                PbsDefinitions.PBS
                        .getSemanticTokenProvider()
                        .tokenize(
                                """
                                struct Vec2 {}
                                service Log {}
                                host Input {}
                                enum ResultKind { Ok = 1; }

                                fn main() -> void {
                                  const answer: int = 42;
                                  let value = new Vec2();
                                  value.length();
                                  Log.info();
                                  Input.read();
                                  let kind: ResultKind;
                                }
                                """);

        assertTrue(
                semanticTokens.stream()
                        .anyMatch(token ->
                                token.semanticKey()
                                        .equals(PbsSemanticKind.BUILTIN_TYPE.semanticKey())));
        assertTrue(
                semanticTokens.stream()
                        .anyMatch(token ->
                                token.semanticKey()
                                        .equals(PbsSemanticKind.FUNCTION.semanticKey())));
        assertTrue(
                semanticTokens.stream()
                        .anyMatch(token ->
                                token.semanticKey().equals(PbsSemanticKind.CONST.semanticKey())));
        assertTrue(
                semanticTokens.stream()
                        .anyMatch(token ->
                                token.semanticKey()
                                        .equals(PbsSemanticKind.BUILTIN_TYPE.semanticKey())));
        assertTrue(
                semanticTokens.stream()
                        .anyMatch(token ->
                                token.semanticKey()
                                        .equals(PbsSemanticKind.CONSTRUCTOR.semanticKey())));
        assertTrue(
                semanticTokens.stream()
                        .anyMatch(token ->
                                token.semanticKey().equals(PbsSemanticKind.METHOD.semanticKey())));
        assertTrue(
                semanticTokens.stream()
                        .anyMatch(token ->
                                token.semanticKey().equals(PbsSemanticKind.SERVICE.semanticKey())));
        assertTrue(
                semanticTokens.stream()
                        .anyMatch(token ->
                                token.semanticKey().equals(PbsSemanticKind.HOST.semanticKey())));
        assertTrue(
                semanticTokens.stream()
                        .anyMatch(token ->
                                token.semanticKey().equals(PbsSemanticKind.ENUM.semanticKey())));
    }

    @Test
    void firstPaintClassifiesLexicalTokensBeforeSyntaxAndImportResolution() {
        final var provider = PbsDefinitions.PBS.getSemanticTokenProvider();
        final var text =
                """
                import { Log } from @sdk:log;
                fn main() -> void {
                  let local = 42;
                  Log.info("hello", 42);
                }
                """;
        final var lexical = provider.initialTokens(text, 100, () -> {});
        final var refined = provider.tokenize(text);
        assertTrue(lexical.stream().anyMatch(token -> token.semanticKey().equals("pbs-keyword")));
        assertTrue(lexical.stream().anyMatch(token -> token.semanticKey().equals("pbs-string")));
        assertTrue(lexical.stream().anyMatch(token -> token.semanticKey().equals("pbs-number")));
        assertFalse(lexical.stream().anyMatch(token -> token.semanticKey().equals("pbs-service")));
        assertFalse(lexical.stream().anyMatch(token -> token.semanticKey().equals("pbs-local")));
        assertTrue(refined.stream().anyMatch(token -> token.semanticKey().equals("pbs-service")));
        assertTrue(refined.stream().anyMatch(token -> token.semanticKey().equals("pbs-local")));
    }

    @Test
    void firstPaintStopsAtWholeTokensAndCanCancelWithinALongToken() {
        final var provider = PbsDefinitions.PBS.getSemanticTokenProvider();
        assertEquals(
                List.of(
                        new FrontendSemanticToken(0, 3, "pbs-keyword"),
                        new FrontendSemanticToken(4, 10, "pbs-keyword")),
                provider.initialTokens("pub struct Widget {}", 2, () -> {}));
        final var calls = new AtomicInteger();
        assertThrows(
                CancellationException.class,
                () ->
                        provider.initialTokens(
                                "\"" + "x".repeat(24_000) + "\"",
                                3,
                                () -> {
                                    if (calls.incrementAndGet() == 3)
                                        throw new CancellationException();
                                }));
    }

    @Test
    void shouldClassifyStdlibImportsUsingTheirPublishedBarrelKinds() {
        final List<FrontendSemanticToken> semanticTokens =
                PbsDefinitions.PBS
                        .getSemanticTokenProvider()
                        .tokenize(
                                """
                                import { Log } from @sdk:log;
                                import { Composer } from @sdk:composer;
                                import { Color as Paint } from @core:color;

                                fn main() -> void {
                                  Log.info("hello");
                                  Composer.emit_screen_sprite(0, 0, 0, 0, 0, 0, false, false, 0);
                                  let paint: Paint;
                                }
                                """);

        assertTrue(
                semanticTokens.stream()
                        .anyMatch(token ->
                                token.semanticKey().equals(PbsSemanticKind.SERVICE.semanticKey())));
        assertTrue(
                semanticTokens.stream()
                        .anyMatch(token ->
                                token.semanticKey()
                                        .equals(PbsSemanticKind.BUILTIN_TYPE.semanticKey())));
    }

    @Test
    void shouldClassifyAssetRootedAliasesUsingDedicatedSemanticKind() {
        final List<FrontendSemanticToken> semanticTokens =
                PbsDefinitions.PBS
                        .getSemanticTokenProvider()
                        .tokenize(
                                """
                                import { Assets } from @sdk:asset;

                                fn main() -> void {
                                  Assets.load(assets.ui.atlas2, 3);
                                }
                                """);

        final long assetTokenCount =
                semanticTokens.stream()
                        .filter(token ->
                                token.semanticKey().equals(PbsSemanticKind.ASSET.semanticKey()))
                        .count();

        assertEquals(3, assetTokenCount);
    }

    @Test
    void shouldClassifyBuiltinTypesExposedByImportedStdlibModules() {
        final List<FrontendSemanticToken> semanticTokens =
                PbsDefinitions.PBS
                        .getSemanticTokenProvider()
                        .tokenize(
                                """
                                import { Pad, Button, Touch } from @sdk:input;

                                fn main() -> void {
                                  let touch : long = Touch.x();
                                  let held : long = Pad.hold(Button.A);
                                }
                                """);

        assertTrue(
                semanticTokens.stream()
                                .filter(token ->
                                        token.semanticKey()
                                                .equals(PbsSemanticKind.BUILTIN_TYPE.semanticKey()))
                                .count()
                        >= 2);
    }
}
