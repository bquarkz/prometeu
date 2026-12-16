package p.studio.compiler.services;

import java.util.List;

public record FrontendSignatureHelp(
        List<FrontendSignature> signatures,
        int activeSignature,
        int activeParameter) {

    public FrontendSignatureHelp {
        signatures = signatures == null ? List.of() : List.copyOf(signatures);
        if (activeSignature < 0) {
            throw new IllegalArgumentException("activeSignature must be >= 0");
        }
        if (activeParameter < 0) {
            throw new IllegalArgumentException("activeParameter must be >= 0");
        }
    }

    public static FrontendSignatureHelp empty() {
        return new FrontendSignatureHelp(List.of(), 0, 0);
    }
}
