package p.studio.compiler.pbs.semantics;

import java.util.List;
import java.util.Objects;

public record PbsEditorialSignatureHelp(
        List<PbsEditorialSignature> signatures, int activeSignature, int activeParameter) {
    public PbsEditorialSignatureHelp {
        signatures = List.copyOf(Objects.requireNonNull(signatures, "signatures"));
        if (signatures.isEmpty()) {
            throw new IllegalArgumentException("signatures must not be empty");
        }
        if (activeSignature < 0 || activeSignature >= signatures.size()) {
            throw new IllegalArgumentException(
                    "activeSignature must reference one of the provided signatures");
        }
        if (activeParameter < 0) {
            throw new IllegalArgumentException("activeParameter must be >= 0");
        }
    }
}
