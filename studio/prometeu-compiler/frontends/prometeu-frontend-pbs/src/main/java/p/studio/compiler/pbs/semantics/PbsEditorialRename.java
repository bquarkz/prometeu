package p.studio.compiler.pbs.semantics;

import java.util.List;
import java.util.Objects;

public record PbsEditorialRename(
        String refusal,
        String originalName,
        PbsEditorialLocation placeholder,
        List<PbsEditorialLocation> identity,
        List<PbsEditorialLocation> sites) {

    public PbsEditorialRename {
        refusal = refusal == null ? "" : refusal;
        identity = identity == null ? List.of() : List.copyOf(identity);
        sites = sites == null ? List.of() : List.copyOf(sites);
    }

    public static PbsEditorialRename refused(final String reason) {
        return new PbsEditorialRename(
                reason == null || reason.isBlank() ? "not renameable" : reason,
                "",
                null,
                List.of(),
                List.of());
    }

    public static PbsEditorialRename applied(
            final String originalName,
            final PbsEditorialLocation placeholder,
            final List<PbsEditorialLocation> identity,
            final List<PbsEditorialLocation> sites) {
        return new PbsEditorialRename(
                "",
                Objects.requireNonNull(originalName, "originalName"),
                Objects.requireNonNull(placeholder, "placeholder"),
                identity,
                sites);
    }

    public boolean allowed() {
        return refusal.isBlank() && placeholder != null && !identity.isEmpty() && !sites.isEmpty();
    }
}
