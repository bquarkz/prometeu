package p.studio.language.api;

import java.util.function.BooleanSupplier;

public interface HighlightLanguage {
    HighlightResult analyze(HighlightSnapshot snapshot, BooleanSupplier cancelled);
}
