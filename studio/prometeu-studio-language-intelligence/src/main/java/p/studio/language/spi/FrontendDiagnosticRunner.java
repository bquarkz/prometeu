package p.studio.language.spi;

import java.util.function.BooleanSupplier;
import p.studio.compiler.services.*;
import p.studio.language.api.DiagnosticSnapshot;

@FunctionalInterface
public interface FrontendDiagnosticRunner {
    FrontendDiagnosticResult analyze(
            FrontendDiagnosticProvider provider,
            FrontendDiagnosticSnapshot input,
            DiagnosticSnapshot snapshot,
            BooleanSupplier cancelled);
}
