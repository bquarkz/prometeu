package p.studio.compiler.services;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;

public record FrontendSignatureHelpResult(
        List<FrontendSignature> signatures,
        OptionalInt activeSignature,
        int activeParameter,
        boolean complete,
        boolean available,
        Optional<FrontendSignatureHelpRange> callRange) {
    public FrontendSignatureHelpResult(
            List<FrontendSignature> signatures,
            OptionalInt activeSignature,
            int activeParameter,
            boolean complete,
            boolean available) {
        this(signatures, activeSignature, activeParameter, complete, available, Optional.empty());
    }

    public FrontendSignatureHelpResult {
        signatures = List.copyOf(signatures);
        Objects.requireNonNull(activeSignature);
        Objects.requireNonNull(callRange);
    }
}
