package p.studio.compiler.services;

import java.util.Objects;

/** Language-provided display text, independent from symbol identity or navigation. */
public record FrontendSymbolPresentation(String declaration, String kindLabel, String modifier) {
    public static final FrontendSymbolPresentation DEFAULT =
            new FrontendSymbolPresentation("", "", "");

    public FrontendSymbolPresentation {
        Objects.requireNonNull(declaration);
        Objects.requireNonNull(kindLabel);
        Objects.requireNonNull(modifier);
    }
}
