package p.studio.language.api;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;

/** A missing active signature means that no candidate was semantically selected. */
public record SignatureHelpResult(
        List<SignatureHelpCandidate> candidates,
        OptionalInt activeSignature,
        int activeParameter,
        boolean complete,
        boolean available,
        Optional<SignatureHelpRange> callRange) {
    public SignatureHelpResult(
            List<SignatureHelpCandidate> candidates,
            OptionalInt activeSignature,
            int activeParameter,
            boolean complete,
            boolean available) {
        this(candidates, activeSignature, activeParameter, complete, available, Optional.empty());
    }

    public SignatureHelpResult {
        candidates = List.copyOf(candidates);
        Objects.requireNonNull(activeSignature);
        Objects.requireNonNull(callRange);
        if (activeParameter < 0
                || (activeSignature.isPresent()
                        && (activeSignature.getAsInt() < 0
                                || activeSignature.getAsInt() >= candidates.size())))
            throw new IllegalArgumentException("invalid active signature or parameter");
    }
}
