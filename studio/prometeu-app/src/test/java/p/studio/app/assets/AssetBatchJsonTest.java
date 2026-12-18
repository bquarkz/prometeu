package p.studio.app.assets;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.api.assets.AssetBatches.*;
import p.studio.api.assets.AssetReference;

class AssetBatchJsonTest {
    @Test
    void previousTilemapRequestsReopenWithTheCurrentOperationName() throws Exception {
        var mapper = AssetBatchJson.mapper(new ObjectMapper());
        var empty = new SceneTile(false, null, 0, false, false);
        var layer = new SceneLayer(false, null, 0, 1, 1, 1, 1, List.of(empty));
        var request =
                new ComposeTilemap(
                        "paint", AssetReference.forAssetId(2), Collections.nCopies(4, layer));
        var encoded = mapper.readTree(mapper.writerFor(Mutation.class).writeValueAsBytes(request));
        assertEquals("compose_tilemap", encoded.path("kind").asText());
        ((ObjectNode) encoded).put("kind", "compose_scene");
        assertEquals(request, mapper.treeToValue(encoded, Mutation.class));
    }
}
