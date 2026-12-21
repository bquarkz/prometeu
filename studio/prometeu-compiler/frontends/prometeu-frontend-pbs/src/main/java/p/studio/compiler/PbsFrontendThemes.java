package p.studio.compiler;

import java.util.List;
import p.studio.compiler.models.FrontendEditorPaletteSpec;
import p.studio.compiler.models.FrontendTokenStyleSpec;
import p.studio.compiler.models.FrontendVisualThemeSpec;

public class PbsFrontendThemes {
    public static final FrontendVisualThemeSpec DEFAULT_PBS =
            new FrontendVisualThemeSpec(
                    "pbs-default",
                    "PBS Default",
                    new FrontendEditorPaletteSpec(
                            "#d9e2ec", "#2f3f5b", "#23314a", "#6b7f99", "#241f38", "#b392f0",
                            "#f5efff"),
                    List.of(
                            new FrontendTokenStyleSpec(
                                    "pbs-comment", "#8b949e", true, false, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-string", "#d8b86a", false, false, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-number", "#ff8cc6", false, false, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-literal", "#7fb8ff", false, false, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-lifecycle", "#ff7b72", false, true, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-keyword", "#7fb8ff", false, false, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-operator", "#c9d1d9", false, false, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-punctuation", "#8b949e", false, false, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-function", "#7ee787", false, true, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-method", "#7ee787", false, false, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-constructor", "#7ee787", false, true, false),
                            new FrontendTokenStyleSpec("pbs-struct", "#56d4dd", true, false, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-contract", "#79c0ff", false, false, true),
                            new FrontendTokenStyleSpec("pbs-host", "#c297ff", false, false, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-builtin-type", "#56d4dd", false, false, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-service", "#ff8e7a", false, true, false),
                            new FrontendTokenStyleSpec("pbs-asset", "#c297ff", false, false, false),
                            new FrontendTokenStyleSpec("pbs-error", "#ff7b72", false, false, true),
                            new FrontendTokenStyleSpec("pbs-enum", "#56d4dd", false, true, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-callback", "#ffb3e6", false, false, false),
                            new FrontendTokenStyleSpec("pbs-global", "#f778ba", true, false, false),
                            new FrontendTokenStyleSpec("pbs-const", "#ffab70", false, true, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-implements", "#a5d6ff", false, false, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-identifier", "#d4d4d4", false, false, false),
                            new FrontendTokenStyleSpec("pbs-local", "#8fd9ac", false, false, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-parameter", "#ffc883", false, false, false),
                            new FrontendTokenStyleSpec("pbs-field", "#ff9eb2", false, false, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-attribute", "#f0bb7a", false, true, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-attribute-argument", "#d9b8ff", false, false, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-module", "#9dd6f0", false, false, false)),
                    FrontendVisualThemeSpec.ThemeTone.DARK);

    public static final FrontendVisualThemeSpec LIGHT_PBS =
            new FrontendVisualThemeSpec(
                    "pbs-light",
                    "PBS Light",
                    new FrontendEditorPaletteSpec(
                            "#302a3b", "#e6dbed", "#eee4f2", "#5f536a", "#eee7d7", "#70478b",
                            "#302a3b"),
                    List.of(
                            new FrontendTokenStyleSpec(
                                    "pbs-comment", "#56606d", true, false, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-string", "#6e4b10", false, false, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-number", "#8a2456", false, false, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-literal", "#255584", false, false, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-lifecycle", "#982c27", false, true, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-keyword", "#155c9e", false, false, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-operator", "#414753", false, false, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-punctuation", "#515b68", false, false, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-function", "#23613b", false, true, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-method", "#2f6846", false, false, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-constructor", "#315b31", false, true, false),
                            new FrontendTokenStyleSpec("pbs-struct", "#215d66", true, false, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-contract", "#225a83", false, false, true),
                            new FrontendTokenStyleSpec("pbs-host", "#60358a", false, false, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-builtin-type", "#236268", false, false, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-service", "#8a3c2d", false, true, false),
                            new FrontendTokenStyleSpec("pbs-asset", "#683879", false, false, false),
                            new FrontendTokenStyleSpec("pbs-error", "#9c302a", false, false, true),
                            new FrontendTokenStyleSpec("pbs-enum", "#265f62", false, true, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-callback", "#7d3469", false, false, false),
                            new FrontendTokenStyleSpec("pbs-global", "#853c6c", true, false, false),
                            new FrontendTokenStyleSpec("pbs-const", "#884522", false, true, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-implements", "#315879", false, false, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-identifier", "#42424c", false, false, false),
                            new FrontendTokenStyleSpec("pbs-local", "#1d654d", false, false, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-parameter", "#754a21", false, false, false),
                            new FrontendTokenStyleSpec("pbs-field", "#812d50", false, false, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-attribute", "#86472a", false, true, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-attribute-argument", "#543b7e", false, false, false),
                            new FrontendTokenStyleSpec(
                                    "pbs-module", "#226081", false, false, false)),
                    FrontendVisualThemeSpec.ThemeTone.LIGHT);
}
