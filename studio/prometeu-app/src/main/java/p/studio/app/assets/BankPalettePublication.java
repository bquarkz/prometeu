package p.studio.app.assets;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import p.packer.PackerWorkspaceService;
import p.packer.messages.ApplyPaletteOverhaulingRequest;
import p.packer.messages.AssetReference;
import p.packer.messages.PackerProjectContext;
import p.studio.api.assets.AssetSummary;
import p.studio.api.assets.metadata.AssetStudioGlyphMaterialMetadata;
import p.studio.api.project.ProjectReference;

final class BankPalettePublication {
    static Map<String, List<Integer>> active(JsonNode manifest) {
        var result = new LinkedHashMap<String, List<Integer>>();
        for (var row : manifest.path("output").path("pipeline").path("palettes")) {
            var colors = new ArrayList<Integer>();
            row.path("palette").path("rgba8888").forEach(value -> colors.add(value.intValue()));
            result.put(row.path("palette_id").asText(), colors);
        }
        return result;
    }

    static Map<String, List<Integer>> active(
            AssetStudioGlyphMaterialMetadata material, Map<String, List<Integer>> previous) {
        var active = new LinkedHashMap<String, List<Integer>>();
        for (var schema : material.schemas()) {
            var colors =
                    schema.materialIndices().entrySet().stream()
                            .sorted(Map.Entry.comparingByKey())
                            .map(e -> (int) Long.parseLong(e.getValue().substring(1), 16))
                            .toList();
            active.put("original:" + schema.schemaId(), colors);
        }
        for (var palette : material.palettes())
            if (previous.containsKey(palette.paletteId()))
                active.put(palette.paletteId(), palette.convertedRgba8888Colors());
        return active;
    }

    static Integer slot(JsonNode manifest, String id) {
        var slots = manifest.path("palette_slots");
        for (int i = 0; i < slots.size(); i++) {
            if (id.equals(slots.get(i).textValue())) return i;
        }
        return null;
    }

    static void apply(
            PackerWorkspaceService packer,
            ProjectReference project,
            AssetSummary bank,
            Map<String, List<Integer>> active,
            Set<String> retired) {
        var result =
                packer.applyPaletteOverhauling(
                        request(
                                new PackerProjectContext(project.name(), project.rootPath()),
                                bank.reference().value(),
                                active,
                                retired));
        if (!result.success()) throw new IllegalArgumentException(result.errorMessage());
    }

    static ApplyPaletteOverhaulingRequest request(
            PackerProjectContext project,
            String bank,
            Map<String, List<Integer>> active,
            Set<String> retired) {
        return new ApplyPaletteOverhaulingRequest(
                project, AssetReference.of(bank), rows(active), retired);
    }

    static List<Map<String, Object>> rows(Map<String, List<Integer>> active) {
        return active.entrySet().stream()
                .map(entry ->
                        Map.<String, Object>of(
                                "palette_id", entry.getKey(), "rgba8888", entry.getValue()))
                .toList();
    }
}
