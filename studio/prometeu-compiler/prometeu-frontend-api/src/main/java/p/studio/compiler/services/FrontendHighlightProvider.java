package p.studio.compiler.services;

import java.util.function.BooleanSupplier;

@FunctionalInterface
public interface FrontendHighlightProvider {
    FrontendHighlightResult analyze(FrontendHighlightSnapshot snapshot, BooleanSupplier cancelled);
}
