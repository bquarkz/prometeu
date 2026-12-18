package p.studio.api.localization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static p.studio.api.localization.ModuleResources.*;

import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ModuleResourcesTest {
    @Test
    void regionalPrecedenceAndModuleIdentity() {
        var first = new ResourceId("@first:lights", "brightness", Format.TEXT);
        var second = new ResourceId("@second:lights", "brightness", Format.TEXT);
        var producer =
                Map.of(
                        first,
                        Map.of("pt", "produtor", "pt-BR", "brasil"),
                        second,
                        Map.of("pt", "outro"));
        var supplement =
                Map.of(first, Map.of("pt-BR", "complemento"), second, Map.of("pt-BR", "regional"));
        Catalog p = (id, tag) -> producer.getOrDefault(id, Map.of()).get(tag);
        Catalog c = (id, tag) -> supplement.getOrDefault(id, Map.of()).get(tag);
        var locale = Locale.forLanguageTag("pt-BR");
        assertEquals("brasil", resolve(first, locale, p, c, "original"));
        assertEquals("regional", resolve(second, locale, p, c, "original"));
        assertEquals("outro", resolve(second, Locale.forLanguageTag("pt-PT"), p, c, "original"));
        assertEquals("original", resolve(second, Locale.ENGLISH, p, c, "original"));
        assertEquals(
                "original",
                resolve(
                        new ResourceId("@first:lights", "brightness", Format.MARKDOWN),
                        locale,
                        p,
                        c,
                        "original"));
    }
}
