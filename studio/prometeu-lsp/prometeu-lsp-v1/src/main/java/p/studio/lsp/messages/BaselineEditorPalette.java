package p.studio.lsp.messages;

import java.util.Objects;

public record BaselineEditorPalette(
        String baseForeground,
        String selectionBackground,
        String activeHighlightBackground,
        String lineNumberForeground,
        String statusChipBackground,
        String statusChipBorder,
        String statusChipForeground) {

    public BaselineEditorPalette {
        baseForeground = requireText(baseForeground, "baseForeground");
        selectionBackground = requireText(selectionBackground, "selectionBackground");
        activeHighlightBackground = requireText(activeHighlightBackground, "activeHighlightBackground");
        lineNumberForeground = requireText(lineNumberForeground, "lineNumberForeground");
        statusChipBackground = requireText(statusChipBackground, "statusChipBackground");
        statusChipBorder = requireText(statusChipBorder, "statusChipBorder");
        statusChipForeground = requireText(statusChipForeground, "statusChipForeground");
    }

    private static String requireText(
            final String value,
            final String field) {
        final String candidate = Objects.requireNonNull(value, field).trim();
        if (candidate.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return candidate;
    }
}
