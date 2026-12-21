package p.studio.compiler.services;

import java.util.function.BooleanSupplier;

@FunctionalInterface
public interface FrontendDiagnosticProvider {
    FrontendDiagnosticResult analyze(
            FrontendDiagnosticSnapshot snapshot, BooleanSupplier cancelled);
}
