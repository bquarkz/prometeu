package p.studio.app.assets;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.assets.GlyphBanks;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class StudioGlyphLayoutTest {
    private final ObjectMapper json = new ObjectMapper();
    @TempDir Path bank;

    @Test void migratesLegacyCoordinatesAndPersistsExpandedSlots() throws Exception {
        Files.writeString(bank.resolve("asset.json"), "{\"output\":{\"metadata\":{\"tile_size\":\"16x16\"}}}");
        var entries = new ArrayList<GlyphBanks.Entry>();
        for (int i = 0; i < 17; i++) entries.add(new GlyphBanks.Entry("id" + i, i, i + ".png", null, null, ""));
        json.writeValue(bank.resolve(StudioGlyphLayout.FILE).toFile(), Map.of("version", 1, "slots", Map.of("id16", 16)));
        var positions = StudioGlyphLayout.read(json, bank, entries, 4096);
        assertEquals(64, positions.get("id16"));
        var moved = new LinkedHashMap<>(positions);
        moved.put("id16", 5000);
        json.writeValue(bank.resolve(StudioGlyphLayout.FILE).toFile(), StudioGlyphLayout.document(moved));
        assertEquals(moved, StudioGlyphLayout.read(json, bank, entries, 4096));
        assertEquals(16, entries.get(16).index());
    }

    @Test void fullBankHasRoomToMoveAndReopen() throws Exception {
        Files.writeString(bank.resolve("asset.json"), "{\"output\":{\"metadata\":{\"tile_size\":\"8x8\"}}}");
        var entries = new ArrayList<GlyphBanks.Entry>();
        for (int i = 0; i < 4096; i++) entries.add(new GlyphBanks.Entry("id" + i, i, i + ".png", null, null, ""));
        var positions = StudioGlyphLayout.read(json, bank, entries, 4096);
        assertEquals(4096, positions.size());
        positions.put("id0", 8191);
        json.writeValue(bank.resolve(StudioGlyphLayout.FILE).toFile(), StudioGlyphLayout.document(positions));
        assertEquals(positions, StudioGlyphLayout.read(json, bank, entries, 4096));
    }
    @Test void migratesLegacyWithActualImageDimensionsAndPreservesPositions() throws Exception {
        Files.writeString(bank.resolve("asset.json"), "{\"output\":{\"metadata\":{\"tile_size\":\"16x16\"}}}");
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(32,32,java.awt.image.BufferedImage.TYPE_INT_ARGB),"png",bank.resolve("a.png").toFile());
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(64,256,java.awt.image.BufferedImage.TYPE_INT_ARGB),"png",bank.resolve("b.png").toFile());
        var entries=java.util.List.of(new GlyphBanks.Entry("a",0,"a.png",null,null,""),new GlyphBanks.Entry("b",1,"b.png",null,null,""));
        json.writeValue(bank.resolve(StudioGlyphLayout.FILE).toFile(),Map.of("version",2,"columns",64,"slots",Map.of("a",0,"b",1)));
        var positions=StudioGlyphLayout.readPixels(json,bank,entries,4096);
        assertEquals(new GlyphBanks.Point(0,0),positions.get("a"));
        assertEquals(new GlyphBanks.Point(32,0),positions.get("b"));
        StudioGlyphLayout.validate(positions,StudioGlyphLayout.dimensions(bank,entries));
        json.writeValue(bank.resolve(StudioGlyphLayout.FILE).toFile(),StudioGlyphLayout.pixelDocument(positions));
        assertEquals(positions,StudioGlyphLayout.readPixels(json,bank,entries,4096));
        assertThrows(IllegalArgumentException.class,()->StudioGlyphLayout.validate(Map.of("a",new GlyphBanks.Point(0,0),"b",new GlyphBanks.Point(31,0)),StudioGlyphLayout.dimensions(bank,entries)));
        assertDoesNotThrow(()->StudioGlyphLayout.validate(Map.of("a",new GlyphBanks.Point(0,0),"b",new GlyphBanks.Point(32,0)),StudioGlyphLayout.dimensions(bank,entries)));
    }
    @Test void oldAtlasBatchJsonRemainsReadable() throws Exception {
        var mapper=AssetBatchJson.mapper(json);
        var value=mapper.readValue("{\"kind\":\"edit_glyph_atlas\",\"changeId\":\"old\",\"bank\":\"assets/hero\",\"paths\":[],\"copies\":{},\"expected\":{\"a\":0},\"positions\":{\"a\":1}}",p.studio.api.assets.AssetBatches.Mutation.class);
        var edit=assertInstanceOf(p.studio.api.assets.AssetBatches.EditGlyphAtlas.class,value);assertEquals(Map.of("a",0),edit.expected());assertNull(edit.expectedPixels());
        var roundTrip=mapper.readValue(mapper.writeValueAsBytes(edit),p.studio.api.assets.AssetBatches.Mutation.class);assertEquals(edit,roundTrip);
    }
}
