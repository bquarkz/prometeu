package p.studio.lsp.messages;

import java.util.List;
import java.util.Objects;

public record BaselineSignatureHelp(
        List<BaselineSignature> signatures, int activeSignature, int activeParameter) {
    public BaselineSignatureHelp {
        signatures = List.copyOf(Objects.requireNonNull(signatures, "signatures"));
        if (!signatures.isEmpty()
                && (activeSignature < 0 || activeSignature >= signatures.size())) {
            throw new IllegalArgumentException(
                    "activeSignature must reference one of the provided signatures");
        }
        if (activeParameter < 0) {
            throw new IllegalArgumentException("activeParameter must be >= 0");
        }
    }
}
