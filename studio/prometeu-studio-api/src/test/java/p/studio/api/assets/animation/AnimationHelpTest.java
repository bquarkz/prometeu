package p.studio.api.assets.animation;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.animation.AnimationDiagnostic;
import p.studio.api.localization.ModuleResources;

class AnimationHelpTest {
    private final AnimationDiagnostic error =
            new AnimationDiagnostic(
                    "empty_clip", "/frames", "Clip needs at least one frame", "p.animation");

    @Test
    void resolvesProducerAndConsumerExplanations() {
        ModuleResources.Catalog none = (resource, locale) -> null;
        assertTrue(
                AnimationHelp.explain(error, Locale.forLanguageTag("pt"), none)
                        .contains("não tem quadros"));
        assertTrue(AnimationHelp.explain(error, Locale.ENGLISH, none).contains("no frames"));
        assertEquals(
                "Ajuda regional",
                AnimationHelp.explain(
                        error,
                        Locale.forLanguageTag("pt-BR"),
                        (resource, locale) ->
                                locale.equals("pt-BR") ? "Ajuda regional" : "Complemento"));
        assertTrue(
                AnimationHelp.explain(
                                error,
                                Locale.forLanguageTag("pt"),
                                (resource, locale) -> "Complemento")
                        .contains("não tem quadros"));
    }

    @Test
    void readsConsumerRegionalMarkdown(@TempDir Path project) throws Exception {
        var directory = Files.createDirectories(project.resolve("i18n/complements/p.animation"));
        Files.writeString(
                directory.resolve("pt_BR.properties"),
                "diagnostic.empty_clip=@markdown:regional.md\n");
        Files.writeString(directory.resolve("regional.md"), "Explicação regional");
        assertEquals(
                "Explicação regional",
                AnimationHelp.explain(error, Locale.forLanguageTag("pt-BR"), project));
        assertTrue(
                AnimationHelp.explain(error, Locale.forLanguageTag("pt"), project)
                        .contains("não tem quadros"));
    }
}
