package p.studio.compiler.models;

import java.util.Objects;

public record FrontendEditorPaletteSpec(
        String baseForeground,
        String selectionBackground,
        String activeHighlightBackground,
        String lineNumberForeground,
        String statusChipBackground,
        String statusChipBorder,
        String statusChipForeground) {

    public FrontendEditorPaletteSpec {
        baseForeground = requireColor(baseForeground, "baseForeground");
        selectionBackground = requireColor(selectionBackground, "selectionBackground");
        activeHighlightBackground = requireColor(activeHighlightBackground, "activeHighlightBackground");
        lineNumberForeground = requireColor(lineNumberForeground, "lineNumberForeground");
        statusChipBackground = requireColor(statusChipBackground, "statusChipBackground");
        statusChipBorder = requireColor(statusChipBorder, "statusChipBorder");
        statusChipForeground = requireColor(statusChipForeground, "statusChipForeground");
    }

    private static String requireColor(
            final String value,
            final String field) {
        final String candidate = Objects.requireNonNull(value, field).trim();
        if (candidate.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return candidate;
    }
}
