package p.studio.compiler.workspaces;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ScenePlayComposition;
import p.studio.compiler.FrontendRegistryService;
import p.studio.compiler.messages.Addressable;
import p.studio.compiler.synth.SyntheticFrontendProvider;

class AssetSurfaceContextLoaderTest {

    @TempDir Path tempDir;

    @Test
    void sourceDiagnosticsPreserveAssetsWithoutLoadingAnimations() throws IOException {
        var assets = tempDir.resolve("assets");
        Files.writeString(
                Files.createDirectories(assets.resolve(".prometeu")).resolve("index.json"),
                "{\"assets\":[{\"asset_id\":1,\"root\":\"sprites\"}]}");
        var bank = Files.createDirectories(assets.resolve("sprites"));
        Files.writeString(bank.resolve("asset.json"), "{\"type\":\"glyph_bank\"}");
        var loader = new AssetSurfaceContextLoader();
        var provider = new SyntheticFrontendProvider();
        var expected = loader.load(tempDir, provider).assets();
        Files.writeString(bank.resolve("animations.studio.json"), "invalid");
        var diagnostic = loader.loadForSourceDiagnostics(tempDir, provider, null);
        assertEquals(expected, diagnostic.assets());
        assertThrows(IllegalStateException.class, () -> loader.load(tempDir, provider));
    }

    @Test
    void derivesIndependentFamilyAddressesAndRejectsDuplicatePublicNames() throws IOException {
        var assets = tempDir.resolve("assets");
        var registry = Files.createDirectories(assets.resolve(".prometeu")).resolve("index.json");
        var roots = List.of("glyphs/enemies/octorok", "sfx/enemies/octorok", "enemies/octorok");
        var docs =
                List.of(
                        "{\"type\":\"glyph_bank\"}",
                        "{\"type\":\"sound_bank\"}",
                        "{\"type\":\"rom\",\"model\":\"Enemy\",\"values\":{\"hp\":8}}");
        var entries = new ArrayList<String>();
        for (int id = 0; id < roots.size(); id++) {
            Files.writeString(
                    Files.createDirectories(assets.resolve(roots.get(id))).resolve("asset.json"),
                    docs.get(id));
            entries.add("{\"asset_id\":" + id + ",\"root\":\"" + roots.get(id) + "\"}");
        }
        Files.writeString(registry, "{\"assets\":[" + String.join(",", entries) + "]}");
        var loader = new AssetSurfaceContextLoader();
        var provider = new SyntheticFrontendProvider();
        var surface = loader.load(tempDir, provider);
        assertEquals(
                List.of(
                        "assets.glyph.enemies.octorok",
                        "assets.sfx.enemies.octorok",
                        "assets.data.enemies.octorok"),
                surface.assets().stream().map(Addressable::address).toList());
        assertEquals(
                List.of(0, 1, 2), surface.assets().stream().map(Addressable::assetId).toList());
        Files.writeString(
                Files.createDirectories(assets.resolve("glyph/enemies/octorok"))
                        .resolve("asset.json"),
                docs.getFirst());
        entries.add("{\"asset_id\":3,\"root\":\"glyph/enemies/octorok\"}");
        Files.writeString(registry, "{\"assets\":[" + String.join(",", entries) + "]}");
        assertTrue(
                assertThrows(
                                AssetSurfaceContextLoader.AssetReadException.class,
                                () -> loader.load(tempDir, provider))
                        .getMessage()
                        .contains("Duplicate address assets.glyph.enemies.octorok"));
    }

    @Test
    void rejectsDuplicateSampleAliasesWithinOneIncludedBank() throws IOException {
        var registry = Files.createDirectories(tempDir.resolve("assets/.prometeu"));
        var index = registry.resolve("index.json");
        var entry =
                """
                {"assets":[{"asset_id":3,"root":"sfx","included_in_build":true}]}
                """;
        Files.writeString(index, entry);
        var bank = Files.createDirectories(tempDir.resolve("assets/sfx"));
        Files.writeString(
                bank.resolve("asset.json"),
                """
                {"type":"sound_bank","artifacts":[{"file":"bank.json"}]}
                """);
        Files.writeString(
                bank.resolve("bank.json"),
                """
                {"samples":[{"sample_id":"a","public_name":"kick"},{"sample_id":"b","public_name":"kick"}]}
                """);
        var loader = new AssetSurfaceContextLoader();
        var provider = new SyntheticFrontendProvider();
        var failure =
                assertThrows(
                        AssetSurfaceContextLoader.AssetReadException.class,
                        () -> loader.load(tempDir, provider));
        assertEquals("E_ASSET_MANIFEST", failure.code());
        assertTrue(failure.getMessage().contains("Duplicate sound public_name: kick"));
        Files.writeString(index, entry.replace("true", "false"));
        assertTrue(loader.load(tempDir, provider).assets().isEmpty());
    }

    @Test
    void scopedGlyphAliasesFollowPackedIndicesAndSkipExcludedTargets() throws IOException {
        var registry = Files.createDirectories(tempDir.resolve("assets/.prometeu"));
        Files.writeString(
                registry.resolve("index.json"),
                """
                {"assets":[{"asset_id":3,"root":"char/link"}]}
                """);
        var bank =
                Files.createDirectories(tempDir.resolve("assets/char/link")).resolve("asset.json");
        var manifest =
                """
                {"type":"glyph_bank","artifacts":[{"index":90,"artifact_id":"front"},{"index":4,"artifact_id":"back"}],
                 "output":{"pipeline":{"palettes":[{"index":16,"palette_id":"original:link"}]}},
                 "public_members":{"tile":{"link-front":"front"},"palette":{"normal":"original:link","night":"excluded"}}}
                """;
        Files.writeString(bank, manifest);
        var loader = new AssetSurfaceContextLoader();
        var provider = new SyntheticFrontendProvider();
        assertEquals(
                Map.of("tile:link-front", 1, "palette:normal", 0),
                loader.load(tempDir, provider).assets().getFirst().integerMembers());
        assertEquals(
                Map.of("tile:front", 1, "tile:back", 0, "palette:original:link", 0),
                loader.load(tempDir, provider).assets().getFirst().stableMembers());
        Files.writeString(bank, manifest.replace("90", "2"));
        var reordered = loader.load(tempDir, provider).assets().getFirst();
        assertEquals(0, reordered.integerMembers().get("tile:link-front"));
        assertEquals(0, reordered.stableMembers().get("tile:front"));
    }

    @Test
    void shouldLoadOnlyIncludedAssetsAsAddressables() throws IOException {
        final var registryDir = tempDir.resolve("assets").resolve(".prometeu");
        Files.createDirectories(registryDir);
        Files.writeString(
                registryDir.resolve("index.json"),
                """
                {
                  "schema_version": 1,
                  "next_asset_id": 4,
                  "assets": [
                    { "asset_id": 3, "root": "ui/atlas2", "included_in_build": true },
                    { "asset_id": 7, "root": "ui/one-more-atlas", "included_in_build": false },
                    { "asset_id": 8, "root": "ui/sound" }
                  ]
                }
                """);

        for (String name : List.of("ui/atlas2", "ui/sound")) {
            var directory = Files.createDirectories(tempDir.resolve("assets").resolve(name));
            Files.writeString(directory.resolve("asset.json"), "{\"type\":\"sound_bank\"}");
        }

        final var surface =
                new AssetSurfaceContextLoader()
                        .load(tempDir, FrontendRegistryService.getDefaultProvider());

        assertEquals(2, surface.assets().size());
        assertEquals("assets.sfx.ui.atlas2", surface.assets().get(0).address());
        assertEquals(3, surface.assets().get(0).assetId());
        assertEquals("assets.sfx.ui.sound", surface.assets().get(1).address());
        assertEquals(8, surface.assets().get(1).assetId());
    }

    @Test
    void tilemapResolverRejectsWrongFamilyUnknownAndAmbiguousUuids() throws IOException {
        var registry =
                Files.createDirectories(tempDir.resolve("assets/.prometeu")).resolve("index.json");
        var glyph = Files.createDirectories(tempDir.resolve("assets/glyphs"));
        Files.writeString(glyph.resolve("asset.json"), "{\"type\":\"glyph_bank\"}");
        var uuid = UUID.randomUUID();
        var entry =
                """
                {"asset_id":1,"asset_uuid":"%s","root":"glyphs"}
                """
                        .formatted(uuid);
        Files.writeString(registry, "{\"assets\":[" + entry + "]}");
        var loader = new AssetSurfaceContextLoader();
        var provider = new SyntheticFrontendProvider();
        var surface = loader.load(tempDir, provider);
        assertTrue(
                assertThrows(IllegalArgumentException.class, () -> surface.resolveTilemap(uuid))
                        .getMessage()
                        .contains("Expected a tilemap at assets.glyph.glyphs"));
        assertTrue(
                assertThrows(
                                IllegalArgumentException.class,
                                () -> surface.resolveTilemap(UUID.randomUUID()))
                        .getMessage()
                        .contains("Unknown tilemap"));
        Files.writeString(
                registry,
                """
                {"assets":[%s,{"asset_id":2,"asset_uuid":"%s","root":"other","included_in_build":false}]}
                """
                        .formatted(entry, uuid));
        var ambiguous = loader.load(tempDir, provider);
        assertTrue(
                assertThrows(IllegalArgumentException.class, () -> ambiguous.resolveTilemap(uuid))
                        .getMessage()
                        .contains("Ambiguous tilemap UUID"));
    }

    @Test
    void shouldReturnEmptySurfaceWhenRegistryIsMissing() {
        final var surface =
                new AssetSurfaceContextLoader()
                        .load(tempDir, FrontendRegistryService.getDefaultProvider());

        assertTrue(surface.assets().isEmpty());
    }

    @Test
    void compileOnlyProviderNeedsAnAdapterOnlyWhenProjectionIsRequested() throws IOException {
        var provider = new SyntheticFrontendProvider();
        var loader = new AssetSurfaceContextLoader();
        assertTrue(loader.load(tempDir, provider).assets().isEmpty());

        var play = new ScenePlayComposition(List.of(new ScenePlayComposition.Row("Level", true)));
        assertUnsupportedProjection(
                assertThrows(
                        AssetSurfaceContextLoader.AssetReadException.class,
                        () -> loader.load(tempDir, provider, play)));

        writeAuthoredAsset();
        assertUnsupportedProjection(
                assertThrows(
                        AssetSurfaceContextLoader.AssetReadException.class,
                        () -> loader.load(tempDir, provider)));
    }

    private void assertUnsupportedProjection(AssetSurfaceContextLoader.AssetReadException failure) {
        assertEquals("E_ROM_AUTHORING", failure.code());
        assertTrue(
                failure.getMessage()
                        .contains("Frontend synth does not provide a ROM authoring adapter"));
    }

    private void writeAuthoredAsset() throws IOException {
        var registry = Files.createDirectories(tempDir.resolve("assets/.prometeu"));
        Files.writeString(
                registry.resolve("index.json"),
                """
                {"assets":[{"asset_id":3,"root":"custom"}]}
                """);
        var asset = Files.createDirectories(tempDir.resolve("assets/custom"));
        Files.writeString(
                asset.resolve("asset.json"),
                """
                {"type":"rom","model":"CustomModel","authoring":{"name":"record"}}
                """);
    }
}
