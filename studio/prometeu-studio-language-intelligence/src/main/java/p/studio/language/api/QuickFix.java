package p.studio.language.api;

import java.util.Objects;

/** A single replacement tied to the diagnostic that justified it in the capture. */
public record QuickFix(
        Diagnostic diagnostic,
        String title,
        int startUtf16,
        int endUtf16,
        String replacement,
        String titleKey) {
    public QuickFix(
            Diagnostic diagnostic, String title, int startUtf16, int endUtf16, String replacement) {
        this(diagnostic, title, startUtf16, endUtf16, replacement, "");
    }

    public QuickFix {
        Objects.requireNonNull(diagnostic);
        Objects.requireNonNull(title);
        Objects.requireNonNull(replacement);
        if (title.isBlank() || startUtf16 < 0 || endUtf16 < startUtf16)
            throw new IllegalArgumentException("Invalid correction");
    }
}
