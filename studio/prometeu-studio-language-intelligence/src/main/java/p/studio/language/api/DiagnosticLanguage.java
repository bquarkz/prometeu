package p.studio.language.api;

import java.util.function.BooleanSupplier;

@FunctionalInterface
public interface DiagnosticLanguage {
    DiagnosticResult analyze(DiagnosticSnapshot snapshot, BooleanSupplier cancelled);
}
