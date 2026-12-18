package p.studio.core.assets.tiled;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class TiledXmlCodecTest {
    private final TiledXmlCodec codec = new TiledXmlCodec();

    @TempDir Path tempDir;

    @Test
    void readsFixtureTmxAndPreservesWaveOneSurfaces() throws Exception {
        var path = tempDir.resolve("workshop.tmx");
        Files.writeString(
                path,
                """
                <map orientation="orthogonal" width="2" height="2" tilewidth="32" tileheight="32">
                  <tileset firstgid="1" source="workshop tiles.tsx"/>
                  <layer id="1" name="Floor" width="2" height="2"><data encoding="csv">1,0,2,1</data></layer>
                  <objectgroup id="2" name="Actors"><object id="1" name="Beacon" x="32" y="0"/></objectgroup>
                </map>
                """);
        var map = codec.readMap(path);
        assertEquals(2, map.width());
        assertEquals(2, map.height());
        assertEquals("workshop tiles.tsx", map.tilesets().getFirst().source());
        assertEquals(List.of(1L, 0L, 2L, 1L), map.tileLayers().getFirst().gids());
        assertEquals("Beacon", map.objectLayers().getFirst().objects().getFirst().name());
    }

    @Test
    void readsFixtureTsxWithPropertiesAndCollisionObjects() throws Exception {
        var path = tempDir.resolve("workshop tiles.tsx");
        Files.writeString(
                path,
                """
                <tileset name="Workshop" tilewidth="32" tileheight="32" tilecount="1" columns="0">
                  <tile id="0">
                    <properties><property name="glyph_id" type="int" value="9"/></properties>
                    <image source="wall.png" width="32" height="32"/>
                    <objectgroup><object id="1" width="32" height="5"/><object id="2" width="5" height="32"/></objectgroup>
                  </tile>
                </tileset>
                """);
        var tileset = codec.readTileset(path);
        assertEquals(32, tileset.tileWidth());
        assertEquals(32, tileset.tileHeight());
        assertEquals(1, tileset.tileCount());
        var tile = tileset.tiles().getFirst();
        assertEquals("glyph_id", tile.properties().getFirst().name());
        assertEquals(2, tile.collisionLayer().objects().size());
    }

    @Test
    void rejectsUnsupportedInfiniteMaps() throws Exception {
        final Path path = tempDir.resolve("infinite.tmx");
        Files.writeString(
                path,
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <map version="1.10" tiledversion="1.12.1" orientation="orthogonal" renderorder="right-down"
                     width="10" height="10" tilewidth="16" tileheight="16" infinite="1"/>
                """);

        assertThrows(TiledUnsupportedFeatureException.class, () -> codec.readMap(path));
    }
}
