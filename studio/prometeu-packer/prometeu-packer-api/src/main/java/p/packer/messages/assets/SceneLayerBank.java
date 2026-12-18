package p.packer.messages.assets;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/** Bank identities carried by the four native TMAP layer headers. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record SceneLayerBank(
        boolean active,
        @JsonProperty("glyph_asset_id") Integer assetId,
        @JsonProperty("glyph_bank_uuid") String uuid) {
    public static final String REQUEST_FILE = "scene-bank.pack-request.json";

    public SceneLayerBank {
        if (uuid != null && (uuid.isBlank() || assetId != null))
            throw new IllegalArgumentException(
                    "Expected one glyph bank identity per tilemap layer");
        if (assetId == null && uuid == null) assetId = 0;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Headers(List<SceneLayerBank> layers) {}

    /** Jackson skips tile arrays when a caller only needs dependency identities. */
    public static List<SceneLayerBank> readPublishedBanks(ObjectMapper mapper, Path request)
            throws IOException {
        return publishedBanks(mapper.readValue(request.toFile(), Headers.class).layers());
    }

    public static List<SceneLayerBank> publishedBanks(List<SceneLayerBank> layers) {
        if (layers == null || layers.size() != 4)
            throw new IllegalArgumentException("Expected four tilemap layers");
        // The native compositor resolves even disabled layer headers when binding the tilemap.
        var fallback =
                layers.stream()
                        .filter(SceneLayerBank::active)
                        .findFirst()
                        .orElseGet(() ->
                                layers.stream()
                                        .filter(bank -> bank.uuid != null || bank.assetId != 0)
                                        .findFirst()
                                        .orElse(layers.getFirst()));
        return layers.stream().map(bank -> bank.active ? bank : fallback).toList();
    }
}
