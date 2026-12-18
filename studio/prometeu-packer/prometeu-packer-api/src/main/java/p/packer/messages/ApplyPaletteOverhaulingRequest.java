package p.packer.messages;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public record ApplyPaletteOverhaulingRequest(
        PackerProjectContext project,
        AssetReference assetReference,
        List<Map<String, Object>> selectedPalettes,
        Set<String> retiredPaletteIds) {

    public ApplyPaletteOverhaulingRequest(
            PackerProjectContext project,
            AssetReference assetReference,
            List<Map<String, Object>> selectedPalettes) {
        this(project, assetReference, selectedPalettes, Set.of());
    }

    public ApplyPaletteOverhaulingRequest {
        retiredPaletteIds = Set.copyOf(retiredPaletteIds);
        Objects.requireNonNull(project, "project");
        Objects.requireNonNull(assetReference, "assetReference");
        selectedPalettes =
                List.copyOf(
                        Objects.requireNonNull(selectedPalettes, "selectedPalettes").stream()
                                .map(palette ->
                                        Map.copyOf(
                                                new LinkedHashMap<>(
                                                        Objects.requireNonNull(
                                                                palette, "palette"))))
                                .toList());
    }
}
