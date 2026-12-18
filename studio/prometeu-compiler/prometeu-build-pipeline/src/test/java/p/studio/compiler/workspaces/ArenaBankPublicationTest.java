package p.studio.compiler.workspaces;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.packer.messages.assets.SceneLayerBank;
import p.studio.compiler.messages.ArenaBankPlan;
import p.studio.compiler.messages.FESurfaceContext.AssetTarget;
import p.studio.compiler.messages.FESurfaceContext.BankLoad;

class ArenaBankPublicationTest {
    @TempDir Path root;

    @Test
    void preservesAuthoredSlotsAndReusesResidentGlyphsAcrossLayers() throws Exception {
        var publication = new ArenaBankPublication(new ObjectMapper());
        var board = new BankLoad(10, 1, "scene_bank");
        var explicit = new BankLoad(2, 2, "glyph_bank");
        String glyph = "59f8872c-2d56-4f82-b9ba-407db970d1da";
        publication.register(10, null, "assets.board", "scene_bank", true, false, root);
        publication.register(1, null, "assets.preloaded", "glyph_bank", true, true, root);
        publication.register(2, null, "assets.explicit", "glyph_bank", true, false, root);
        publication.register(3, glyph, "assets.inferred", "glyph_bank", true, false, root);
        Files.writeString(
                root.resolve(SceneLayerBank.REQUEST_FILE),
                """
                {"layers":[{"active":true,"glyph_bank_uuid":"%s"},
                           {"active":true,"glyph_asset_id":1},
                           {"active":true,"glyph_asset_id":2},
                           {"active":true,"glyph_asset_id":3}]}
                """
                        .formatted(glyph));

        assertEquals(
                List.of(board, explicit, new BankLoad(3, 1, "glyph_bank")),
                plan(publication, List.of(board, explicit)).loads());
        assertThrows(
                IllegalArgumentException.class,
                () -> plan(publication, List.of(board, new BankLoad(2, 0, "glyph_bank"))));
    }

    private ArenaBankPlan plan(ArenaBankPublication publication, List<BankLoad> explicit) {
        var requirements =
                new ArenaBankPlan.Requirements(explicit, publication.dependencies("Lab", explicit));
        return ArenaBankPlan.allocate(Map.of("Lab", requirements), publication.preloaded())
                .get("Lab");
    }

    @Test
    void simultaneousArenasShareBanksAndUseIndependentFamilySlots() {
        var publication = new ArenaBankPublication(new ObjectMapper());
        var first = new AssetTarget(3, true, null, "assets.first", "sound_bank");
        var second = new AssetTarget(8, true, null, "assets.second", "sound_bank");
        var resident = new AssetTarget(5, true, null, "assets.resident", "sound_bank");
        var tile = new AssetTarget(7, true, null, "assets.graphics", "glyph_bank");
        publication.register(5, null, resident.address(), resident.bankFamily(), true, true, root);
        publication.register(12, null, "assets.unused", "sound_bank", true, false, root);
        var plans =
                ArenaBankPlan.allocate(
                        Map.of(
                                "A",
                                        new ArenaBankPlan.Requirements(
                                                List.of(), List.of(second, resident, tile)),
                                "B",
                                        new ArenaBankPlan.Requirements(
                                                List.of(), List.of(second, first, tile, tile))),
                        publication.preloaded());
        assertEquals(Map.of(8, 2, 5, 0, 7, 0), plans.get("A").slots());
        assertEquals(Map.of(3, 1, 8, 2, 7, 0), plans.get("B").slots());
        assertEquals(
                List.of(new BankLoad(7, 0, "glyph_bank"), new BankLoad(8, 2, "sound_bank")),
                plans.get("A").loads());
        assertEquals(3, plans.get("B").loads().size());
    }

    @Test
    void detectsExhaustionBeforeEmittingAnInvalidSlot() {
        var banks =
                IntStream.range(0, 17)
                        .mapToObj(i ->
                                new AssetTarget(i, true, null, "assets.sound_" + i, "sound_bank"))
                        .toList();
        var error =
                assertThrows(
                        IllegalArgumentException.class,
                        () ->
                                ArenaBankPlan.allocate(
                                        Map.of(
                                                "Lab",
                                                new ArenaBankPlan.Requirements(List.of(), banks)),
                                        List.of()));
        Assertions.assertTrue(error.getMessage().contains("assets.sound_16"));
    }
}
