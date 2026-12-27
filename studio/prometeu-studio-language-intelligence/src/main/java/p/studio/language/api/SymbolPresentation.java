package p.studio.language.api;

import java.util.Objects;

/** Language-provided display text, independent from symbol identity or navigation. */
public record SymbolPresentation(String declaration, String kindLabel, String modifier) {
    public static final SymbolPresentation DEFAULT = new SymbolPresentation("", "", "");

    public SymbolPresentation {
        Objects.requireNonNull(declaration);
        Objects.requireNonNull(kindLabel);
        Objects.requireNonNull(modifier);
    }
}
