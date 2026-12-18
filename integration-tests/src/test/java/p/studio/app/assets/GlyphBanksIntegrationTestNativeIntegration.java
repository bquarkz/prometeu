package p.studio.app.assets;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import p.studio.api.assets.*;
import p.studio.core.assets.*;
import p.studio.core.project.*;

@Tag("integration")
class GlyphBanksIntegrationTestNativeIntegration extends GlyphBankAuthoringFixture {
    @Test
    void lastGroupCanBeRemovedInStudioAndRestoredBeforeBuilding() throws Exception {
        var source = source();
        var bank =
                banks.create(
                        "last_group",
                        source.id(),
                        List.of(source.crops().getFirst().id()),
                        p.studio.api.assets.metadata.AssetStudioGlyphSpecialization.SPRITES);
        banks.include(bank.reference(), true);
        var original = banks.palettes(bank.reference()).getFirst();
        var packer = fixture.packer.workspaceService();
        var project =
                new p.packer.messages.PackerProjectContext(fixture.project.name(), fixture.root);
        var pack = new p.packer.messages.PackWorkspaceRequest(project);
        assertEquals(
                p.packer.messages.PackerOperationStatus.SUCCESS,
                p.studio.app.packer.InstalledNativePacker.pack(packer, pack).status());
        var output = fixture.root.resolve("build/assets.pa");
        byte[] before = Files.readAllBytes(output);

        banks.saveGroup(bank.reference(), original.scheme(), original.artifacts(), List.of(), true);
        assertTrue(banks.palettes(bank.reference()).isEmpty());
        var diagnostics =
                packer
                        .validatePackWorkspace(
                                new p.packer.messages.ValidatePackWorkspaceRequest(project))
                        .assets()
                        .getFirst()
                        .diagnostics()
                        .stream()
                        .map(d -> d.code())
                        .toList();
        assertTrue(
                diagnostics.containsAll(List.of("GLYPH_GROUP_REQUIRED", "GLYPH_PALETTE_REQUIRED")),
                diagnostics.toString());
        assertEquals(
                p.packer.messages.PackerOperationStatus.PARTIAL,
                p.studio.app.packer.InstalledNativePacker.pack(packer, pack).status());
        assertArrayEquals(before, Files.readAllBytes(output));
        banks.saveGroup(bank.reference(), "restored", List.of(), original.artifacts(), false);
        assertEquals(
                p.packer.messages.PackerOperationStatus.SUCCESS,
                p.studio.app.packer.InstalledNativePacker.pack(packer, pack).status());
    }

    @Test
    void spriteBudgetAcceptsExactLimitAndRejectsOneMoreCrop() throws Exception {
        var image =
                new java.awt.image.BufferedImage(
                        520, 512, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        var file = temp.resolve("pixel-budget.png");
        javax.imageio.ImageIO.write(image, "png", file.toFile());
        var source =
                images.preview(
                        file, null, new ImageLibrary.Recipe("png", 1, "free", 16, 16), List.of());
        var full = new ImageLibrary.Crop(UUID.randomUUID().toString(), 0, 0, 512, 512);
        var extra = new ImageLibrary.Crop(UUID.randomUUID().toString(), 512, 0, 8, 8);
        source =
                images.confirm(
                        new ImageLibrary.Source(
                                source.id(),
                                source.path(),
                                520,
                                512,
                                16,
                                List.of(full, extra),
                                new ImageLibrary.Recipe("png", 1, "free", 16, 16),
                                source.bitmap()));
        var bank =
                banks.create(
                        "full",
                        source.id(),
                        List.of(full.id()),
                        p.studio.api.assets.metadata.AssetStudioGlyphSpecialization.SPRITES);
        banks.include(bank.reference(), true);
        var result =
                p.studio.app.packer.InstalledNativePacker.pack(
                        fixture.packer.workspaceService(),
                        new p.packer.messages.PackWorkspaceRequest(
                                new p.packer.messages.PackerProjectContext(
                                        fixture.project.name(), fixture.root)));
        assertEquals(
                p.packer.messages.PackerOperationStatus.SUCCESS,
                result.status(),
                result.toString());
        var sourceId = source.id();
        assertThrows(
                RuntimeException.class,
                () -> banks.append(bank.reference(), sourceId, List.of(extra.id())));
        assertEquals(1, banks.entries(bank.reference()).size());
    }

    @Test
    void copyIntoAnIncludedBankRejectsCollisionsAndStaleLayoutsThenBuilds() throws Exception {
        var image = source();
        var bank =
                banks.create(
                        "actors",
                        image.id(),
                        List.of(image.crops().getFirst().id()),
                        p.studio.api.assets.metadata.AssetStudioGlyphSpecialization.SPRITES);
        banks.include(bank.reference(), true);
        var entries = banks.entries(bank.reference());
        var tile = entries.getFirst();
        var baseline = banks.positions(bank.reference(), entries);
        var copyPath = "copy-" + UUID.randomUUID() + ".png";
        var copyId =
                "art-"
                        + UUID.nameUUIDFromBytes(
                                        copyPath.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                                .toString()
                                .replace("-", "");
        var paths = List.of(tile.path(), copyPath);
        var copies = Map.of(copyPath, tile.path());
        var draft = Map.of(tile.id(), 0, copyId, 10);
        var target = bank.root().resolve(copyPath);
        var original = Files.readAllBytes(bank.root().resolve("asset.json"));
        var material = Files.readAllBytes(bank.root().resolve("glyph-material.json"));
        Files.writeString(target, "other file");
        assertThrows(
                IllegalStateException.class,
                () -> banks.saveAtlas(bank.reference(), paths, copies, baseline, draft));
        assertEquals("other file", Files.readString(target));
        Files.delete(target);
        var moved = Map.of(tile.id(), 4);
        banks.savePositions(bank.reference(), baseline, moved);
        assertThrows(
                IllegalStateException.class,
                () -> banks.saveAtlas(bank.reference(), paths, copies, baseline, draft));
        assertFalse(Files.exists(target));
        assertEquals(moved, banks.positions(bank.reference(), entries));
        assertArrayEquals(original, Files.readAllBytes(bank.root().resolve("asset.json")));
        assertArrayEquals(material, Files.readAllBytes(bank.root().resolve("glyph-material.json")));
        var valid = Map.of(tile.id(), 4, copyId, 10);
        banks.saveAtlas(bank.reference(), paths, copies, moved, valid);
        assertEquals(valid, banks.positions(bank.reference(), banks.entries(bank.reference())));
        assertEquals(-1L, Files.mismatch(bank.root().resolve(tile.path()), target));
        var build = fixture.build();
        assertTrue(build.success(), build.diagnostics().toString());
    }

    @Test
    void variantPreviewStorageAndPublicationAreIndependentAndPackerKeepsExactIndices()
            throws Exception {
        var s = source();
        var bank =
                banks.create(
                        "forest",
                        s.id(),
                        s.crops().stream().map(ImageLibrary.Crop::id).toList(),
                        p.studio.api.assets.metadata.AssetStudioGlyphSpecialization.SPRITES);
        var original = banks.palettes(bank.reference()).getFirst();
        var autumn = new ArrayList<>(original.colors());
        autumn.set(0, 0xCC7733FFL);
        String id = UUID.randomUUID().toString();
        banks.savePalette(bank.reference(), id, "Outono", autumn, false);
        assertFalse(
                banks.palettes(bank.reference()).stream()
                        .filter(p -> p.id().equals(id))
                        .findFirst()
                        .orElseThrow()
                        .published());
        var manifest = fixture.json.readTree(bank.root().resolve("asset.json").toFile());
        assertEquals(1, manifest.path("output").path("pipeline").path("palettes").size());
        banks.savePalette(bank.reference(), id, "Outono", autumn, true);
        assertTrue(
                banks.palettes(bank.reference()).stream()
                        .filter(p -> p.id().equals(id))
                        .findFirst()
                        .orElseThrow()
                        .published());
        manifest = fixture.json.readTree(bank.root().resolve("asset.json").toFile());
        assertEquals(2, manifest.path("output").path("pipeline").path("palettes").size());
        assertEquals(
                0xCC7733FF,
                manifest.path("output")
                        .path("pipeline")
                        .path("palettes")
                        .get(1)
                        .path("palette")
                        .path("rgba8888")
                        .get(0)
                        .intValue());
        banks.include(bank.reference(), true);
        var packed =
                p.studio.app.packer.InstalledNativePacker.pack(
                        fixture.packer.workspaceService(),
                        new p.packer.messages.PackWorkspaceRequest(
                                new p.packer.messages.PackerProjectContext(
                                        fixture.project.name(), fixture.root)));
        assertEquals(
                p.packer.messages.PackerOperationStatus.SUCCESS,
                packed.status(),
                packed.toString());
        byte[] bytes = Files.readAllBytes(fixture.root.resolve("build/assets.pa"));
        int payload =
                (int)
                        java.nio.ByteBuffer.wrap(bytes)
                                .order(java.nio.ByteOrder.LITTLE_ENDIAN)
                                .getLong(12);
        var table = fixture.json.readTree(fixture.root.resolve("build/asset_table.json").toFile());
        int offset = payload + table.get(0).path("offset").asInt() + 4 * 12 + 4 * 16 * 16 + 24 * 4;
        assertArrayEquals(
                new byte[] {(byte) 0xCC, 0x77, 0x33, (byte) 0xFF},
                java.util.Arrays.copyOfRange(bytes, offset, offset + 4));
    }

    @Test
    void distinctColorGroupsKeepTheirOwnIndicesVariantsAndAssignments() throws Exception {
        var image =
                new java.awt.image.BufferedImage(
                        32, 32, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 32; y++)
            for (int x = 0; x < 32; x++) {
                int group = (x / 16) + (y / 16) * 2;
                image.setRGB(x, y, 0xff000000 | (group * 0x400000) | ((x % 4) * 4 + y % 4));
            }
        var path = temp.resolve("groups.png");
        javax.imageio.ImageIO.write(image, "png", path.toFile());
        var source = images.importPng(path, 16);
        var crops =
                List.of(
                        new ImageLibrary.Crop(UUID.randomUUID().toString(), 0, 0),
                        new ImageLibrary.Crop(UUID.randomUUID().toString(), 1, 0),
                        new ImageLibrary.Crop(UUID.randomUUID().toString(), 0, 1));
        source = images.saveCrops(source.id(), crops);
        var bank =
                banks.create(
                        "groups",
                        source.id(),
                        crops.subList(0, 2).stream().map(ImageLibrary.Crop::id).toList(),
                        p.studio.api.assets.metadata.AssetStudioGlyphSpecialization.SPRITES);
        var palettes = banks.palettes(bank.reference());
        assertEquals(2, palettes.stream().filter(GlyphBanks.Palette::original).count());
        var second =
                palettes.stream()
                        .filter(p ->
                                p.original()
                                        && p.artifacts()
                                                .contains(
                                                        banks.entries(bank.reference())
                                                                .get(1)
                                                                .id()))
                        .findFirst()
                        .orElseThrow();
        var variantColors = new ArrayList<>(second.colors());
        variantColors.set(0, 0xCC7733FFL);
        String variant = UUID.randomUUID().toString();
        banks.savePalette(
                bank.reference(), variant, "Outono", variantColors, true, second.scheme());
        assertEquals(
                second.scheme(),
                banks.palettes(bank.reference()).stream()
                        .filter(p -> p.id().equals(variant))
                        .findFirst()
                        .orElseThrow()
                        .scheme());
        banks.append(bank.reference(), source.id(), List.of(crops.get(2).id()));
        assertEquals(
                3,
                banks.palettes(bank.reference()).stream()
                        .filter(GlyphBanks.Palette::original)
                        .count());
        assertTrue(banks.consumers(bank.reference()).isEmpty());
        banks.include(bank.reference(), true);
        var before = banks.entries(bank.reference());
        var order = new ArrayList<>(before);
        Collections.reverse(order);
        banks.reorder(bank.reference(), order.stream().map(GlyphBanks.Entry::path).toList());
        banks.include(bank.reference(), true);
        var layout =
                fixture.packer
                        .workspaceService()
                        .getGlyphBankLayout(
                                new p.packer.messages.GetGlyphBankLayoutRequest(
                                        new p.packer.messages.PackerProjectContext(
                                                fixture.project.name(), fixture.root),
                                        UUID.fromString(
                                                fixture
                                                        .catalog
                                                        .list(fixture.project, false)
                                                        .stream()
                                                        .filter(a ->
                                                                a.reference()
                                                                        .equals(bank.reference()))
                                                        .findFirst()
                                                        .orElseThrow()
                                                        .assetUuid())));
        assertEquals(3, layout.glyphs().size());
        var packed =
                p.studio.app.packer.InstalledNativePacker.pack(
                        fixture.packer.workspaceService(),
                        new p.packer.messages.PackWorkspaceRequest(
                                new p.packer.messages.PackerProjectContext(
                                        fixture.project.name(), fixture.root)));
        assertEquals(
                p.packer.messages.PackerOperationStatus.SUCCESS,
                packed.status(),
                packed.toString());
    }
}
