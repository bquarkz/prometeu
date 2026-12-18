package p.studio.compiler.services;

import java.util.List;

/** A resource may have no uses in an exact document workspace. */
public record FrontendAssetRelocation(
        boolean supported, boolean valid, String message, List<FrontendRenameEdit> edits) {
    public FrontendAssetRelocation {
        edits = List.copyOf(edits);
    }

    public static FrontendAssetRelocation unsupported() {
        return new FrontendAssetRelocation(
                false, false, "Asset relocation is unavailable", List.of());
    }

    public static FrontendAssetRelocation refused(String reason) {
        return new FrontendAssetRelocation(true, false, reason, List.of());
    }

    public static FrontendAssetRelocation applied(List<FrontendRenameEdit> edits) {
        return new FrontendAssetRelocation(true, true, "", edits);
    }
}
