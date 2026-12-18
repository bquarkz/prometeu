package p.studio.compiler.models;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.junit.jupiter.api.Test;

final class FrontendSemanticPresentationSpecTest {

    @Test
    void shouldExposeHostProjectionByHostId() {
        final var presentation =
                new FrontendSemanticPresentationSpec(
                        List.of(
                                new FrontendVisualThemeSpec(
                                        "demo-theme",
                                        "Demo Theme",
                                        new FrontendEditorPaletteSpec(
                                                "#111111", "#eeeeee", "#333333", "#777777",
                                                "#111111", "#222222", "#eeeeee"),
                                        List.of(
                                                new FrontendTokenStyleSpec(
                                                        "demo-key",
                                                        "#eeeeee",
                                                        false,
                                                        false,
                                                        false)))),
                        "demo-theme",
                        List.of(
                                new FrontendHostProjectionSpec(
                                        "sample-host",
                                        List.of(
                                                new FrontendHostProjectionEntrySpec(
                                                        "demo-key",
                                                        "keyword",
                                                        List.of("declaration"),
                                                        "variable",
                                                        List.of())))));

        final var sampleProjection =
                presentation.requireHostProjection("sample-host").requireProjection("demo-key");
        assertEquals("keyword", sampleProjection.hostTokenType());
        assertEquals(List.of("declaration"), sampleProjection.hostTokenModifiers());
        assertEquals("variable", sampleProjection.fallbackTokenType());
    }

    @Test
    void shouldRejectDuplicateHostIds() {
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new FrontendSemanticPresentationSpec(
                                List.of(
                                        new FrontendVisualThemeSpec(
                                                "demo-theme",
                                                "Demo Theme",
                                                new FrontendEditorPaletteSpec(
                                                        "#111111", "#eeeeee", "#333333", "#777777",
                                                        "#111111", "#222222", "#eeeeee"),
                                                List.of(
                                                        new FrontendTokenStyleSpec(
                                                                "demo-key",
                                                                "#eeeeee",
                                                                false,
                                                                false,
                                                                false)))),
                                "demo-theme",
                                List.of(
                                        new FrontendHostProjectionSpec(
                                                "sample-host",
                                                List.of(
                                                        new FrontendHostProjectionEntrySpec(
                                                                "demo-key",
                                                                "keyword",
                                                                List.of(),
                                                                "variable",
                                                                List.of()))),
                                        new FrontendHostProjectionSpec(
                                                "sample-host",
                                                List.of(
                                                        new FrontendHostProjectionEntrySpec(
                                                                "demo-key",
                                                                "type",
                                                                List.of(),
                                                                "variable",
                                                                List.of()))))));
    }

    @Test
    void shouldRejectProjectionForUnknownSemanticKey() {
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new FrontendSemanticPresentationSpec(
                                List.of(
                                        new FrontendVisualThemeSpec(
                                                "demo-theme",
                                                "Demo Theme",
                                                new FrontendEditorPaletteSpec(
                                                        "#111111", "#eeeeee", "#333333", "#777777",
                                                        "#111111", "#222222", "#eeeeee"),
                                                List.of(
                                                        new FrontendTokenStyleSpec(
                                                                "demo-key",
                                                                "#eeeeee",
                                                                false,
                                                                false,
                                                                false)))),
                                "demo-theme",
                                List.of(
                                        new FrontendHostProjectionSpec(
                                                "sample-host",
                                                List.of(
                                                        new FrontendHostProjectionEntrySpec(
                                                                "unknown-key",
                                                                "keyword",
                                                                List.of(),
                                                                "variable",
                                                                List.of()))))));
    }

    @Test
    void shouldRejectThemeSetThatDriftsFromDefaultThemeVocabulary() {
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new FrontendSemanticPresentationSpec(
                                List.of(
                                        new FrontendVisualThemeSpec(
                                                "demo-theme",
                                                "Demo Theme",
                                                new FrontendEditorPaletteSpec(
                                                        "#111111", "#eeeeee", "#333333", "#777777",
                                                        "#111111", "#222222", "#eeeeee"),
                                                List.of(
                                                        new FrontendTokenStyleSpec(
                                                                "demo-key",
                                                                "#eeeeee",
                                                                false,
                                                                false,
                                                                false))),
                                        new FrontendVisualThemeSpec(
                                                "demo-theme-2",
                                                "Demo Theme 2",
                                                new FrontendEditorPaletteSpec(
                                                        "#111111", "#eeeeee", "#333333", "#777777",
                                                        "#111111", "#222222", "#eeeeee"),
                                                List.of(
                                                        new FrontendTokenStyleSpec(
                                                                "other-key",
                                                                "#eeeeee",
                                                                false,
                                                                false,
                                                                false)))),
                                "demo-theme",
                                List.of()));
    }
}
