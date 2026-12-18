package p.studio.app.assets;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import p.studio.api.assets.*;
import p.studio.core.assets.*;
import p.studio.core.project.*;

class GlyphBanksIntegrationTest extends GlyphBankAuthoringFixture {
    @Test
    void generatedImageCanSupplyBankCropsWithoutAnOriginFile() throws Exception {
        var id = UUID.randomUUID().toString();
        var crop = new ImageLibrary.Crop(UUID.randomUUID().toString(), 0, 0, 8, 8);
        var bitmap =
                new ImageLibrary.Bitmap(
                        1,
                        8,
                        8,
                        List.of("00000000", "207040FF"),
                        java.util.stream.IntStream.range(0, 8)
                                .mapToObj(y -> Collections.nCopies(8, 1))
                                .toList());
        var composition =
                new ImageComposition(
                        8,
                        8,
                        bitmap.rgba8888(),
                        0,
                        List.of(
                                new ImageComposition.Frame(
                                        150,
                                        List.of(
                                                new ImageComposition.Layer(
                                                        null, null, 0, 0, bitmap)))));
        var source =
                new ImageLibrary.Source(
                        id,
                        null,
                        8,
                        8,
                        8,
                        List.of(),
                        null,
                        bitmap,
                        "Glow",
                        new ImageLibrary.Provenance("Pixelbolt", "0.23.0", null, null, null),
                        new ImageLibrary.Sequence(composition, List.of(bitmap)));
        images.confirm(source);
        assertEquals(source, new FileImageLibrary(fixture.root, path -> () -> {}).get(id));
        images.saveCrops(id, List.of(crop));
        var bank =
                banks.create(
                        "generated",
                        id,
                        List.of(crop.id()),
                        p.studio.api.assets.metadata.AssetStudioGlyphSpecialization.SPRITES);
        assertEquals(
                "sprite",
                fixture.json
                        .readTree(bank.root().resolve("asset.json").toFile())
                        .path("output")
                        .path("metadata")
                        .path("specialization")
                        .asText());
        var entry = banks.entries(bank.reference()).getFirst();
        assertEquals(id, entry.sourceId());
        assertEquals(crop.id(), entry.cropId());
        assertEquals("Glow · 0, 0", entry.label());
        assertEquals(source.sequence(), images.get(id).sequence());
    }

    @Test
    void derivesGlyphFamilyFromTheBankAndRejectsLegacyFolderCollisions() throws Exception {
        var image = source();
        var bank =
                banks.create("enemies.octorok", image.id(), List.of(image.crops().getFirst().id()));
        assertEquals("assets.glyph.enemies.octorok", bank.address(fixture.root.resolve("assets")));
        assertThrows(
                IllegalArgumentException.class,
                () -> banks.createEmpty("assets.glyph.enemies.octorok", 16));
        fixture.glyph("forest", false);
        assertThrows(IllegalArgumentException.class, () -> banks.createEmpty("forest", 8));
        assertThrows(
                IllegalArgumentException.class,
                () -> banks.createEmpty("assets.sfx.enemies.hit", 8));
    }

    @Test
    void invalidTileRejectsCombinedInclusionBeforePublishingAnyFile() throws Exception {
        var bank = fixture.glyph("actors", false);
        assertTrue(
                fixture.commands
                        .updateBuildParticipation(fixture.project, bank, false)
                        .successful());
        var root = fixture.root.resolve("assets/actors");
        var old = banks.details(bank);
        var original =
                GlyphBanks.Settings.from(
                        banks.list().stream()
                                .filter(row -> row.reference().equals(bank))
                                .findFirst()
                                .orElseThrow());
        var settings = new GlyphBanks.Settings(original.specialization(), true, true, true);
        var next = new GlyphBanks.Details("actors_next", "New description");
        var properties =
                new AssetBatches.EditGlyphProperties(
                        "settings",
                        bank,
                        old,
                        new GlyphBanks.Details("actors", next.description()),
                        original,
                        settings);
        var source = fixture.root.resolve("src/main.pbs");
        var text = Files.readString(source);
        var move =
                new AssetBatches.MoveGlyphBank(
                        "rename",
                        bank,
                        next.name(),
                        List.of(
                                new AssetBatches.SourcePatch(
                                        "src/main.pbs", text, text + "// changed")),
                        old,
                        next);
        var registry = fixture.root.resolve("assets/.prometeu/index.json");
        var before = Files.readAllBytes(registry);
        var manifest = Files.readAllBytes(root.resolve("asset.json"));
        Files.delete(root.resolve("red.png"));
        var failure =
                assertThrows(
                        RuntimeException.class,
                        () -> authoring.renameGlyphBank(fixture.root, root, move, properties));
        assertTrue(failure.toString().contains("Invalid glyph bank"), failure.toString());
        assertFalse(Files.exists(root.resolveSibling(next.name())));
        assertArrayEquals(manifest, Files.readAllBytes(root.resolve("asset.json")));
        assertArrayEquals(before, Files.readAllBytes(registry));
        assertEquals(old, banks.details(bank));
        assertEquals(text, Files.readString(source));
    }

    @Test
    void bankHierarchySnapshotIncludesSubtypePreloadAndBuildParticipation() throws Exception {
        var first = fixture.glyph("sprites", true, null);
        var second = fixture.glyph("terrain", false, null);
        var summaries = fixture.catalog.list(fixture.project, false);
        var spriteRoot =
                summaries.stream()
                        .filter(s -> s.reference().equals(first))
                        .findFirst()
                        .orElseThrow()
                        .root();
        var terrainRoot =
                summaries.stream()
                        .filter(s -> s.reference().equals(second))
                        .findFirst()
                        .orElseThrow()
                        .root();
        fixture.json.writeValue(
                spriteRoot.resolve("studio.asset.json").toFile(),
                Map.of("schema_version", 1, "glyph_bank_specialization", "sprites"));
        fixture.json.writeValue(
                terrainRoot.resolve("studio.asset.json").toFile(),
                Map.of("schema_version", 1, "glyph_bank_specialization", "tileset"));
        assertTrue(
                fixture.commands
                        .updateBuildParticipation(fixture.project, first, true)
                        .successful());
        assertTrue(
                fixture.commands
                        .updateBuildParticipation(fixture.project, second, false)
                        .successful());
        var all = banks.list();
        var sprite =
                all.stream().filter(b -> b.reference().equals(first)).findFirst().orElseThrow();
        var terrain =
                all.stream().filter(b -> b.reference().equals(second)).findFirst().orElseThrow();
        assertEquals(
                p.studio.api.assets.metadata.AssetStudioGlyphSpecialization.SPRITES,
                sprite.specialization());
        assertTrue(sprite.preload());
        assertTrue(sprite.included());
        assertTrue(sprite.registered());
        assertEquals(
                p.studio.api.assets.metadata.AssetStudioGlyphSpecialization.TILESET,
                terrain.specialization());
        assertFalse(terrain.preload());
        assertFalse(terrain.included());
        assertTrue(terrain.registered());
        Files.delete(terrainRoot.resolve("studio.asset.json"));
        assertEquals(
                p.studio.api.assets.metadata.AssetStudioGlyphSpecialization.NONE,
                banks.list().stream()
                        .filter(b -> b.reference().equals(second))
                        .findFirst()
                        .orElseThrow()
                        .specialization());
    }

    @Test
    void bankPropertiesCommitTogetherAndRejectStaleState() throws Exception {
        var image = source();
        var created =
                banks.create("properties", image.id(), List.of(image.crops().getFirst().id()));
        var bank =
                banks.list().stream()
                        .filter(b -> b.reference().equals(created.reference()))
                        .findFirst()
                        .orElseThrow();
        var details = banks.details(bank.reference());
        var before = GlyphBanks.Settings.from(bank);
        var settings =
                new GlyphBanks.Settings(
                        p.studio.api.assets.metadata.AssetStudioGlyphSpecialization.SPRITES,
                        true,
                        true,
                        before.registered());
        var next = new GlyphBanks.Details(details.name(), "Configuration saved");
        var initialManifest = fixture.json.readTree(bank.root().resolve("asset.json").toFile());
        banks.saveProperties(bank.reference(), details, next, before, settings);
        var after =
                banks.list().stream()
                        .filter(b -> b.reference().equals(bank.reference()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(settings, GlyphBanks.Settings.from(after));
        assertEquals(next, banks.details(bank.reference()));
        var manifest = fixture.json.readTree(bank.root().resolve("asset.json").toFile());
        assertEquals(
                "sprite", manifest.path("output").path("metadata").path("specialization").asText());
        assertEquals(
                initialManifest.path("output").path("metadata").path("tile_size"),
                manifest.path("output").path("metadata").path("tile_size"));
        assertTrue(manifest.path("preload").path("enabled").asBoolean());
        assertThrows(
                IllegalStateException.class,
                () ->
                        banks.saveProperties(
                                bank.reference(),
                                details,
                                new GlyphBanks.Details(details.name(), "stale"),
                                before,
                                before));
        assertEquals(next, banks.details(bank.reference()));
        assertEquals(
                settings,
                GlyphBanks.Settings.from(
                        banks.list().stream()
                                .filter(b -> b.reference().equals(bank.reference()))
                                .findFirst()
                                .orElseThrow()));
        banks.setLocked(bank.reference(), true);
        assertThrows(
                IllegalStateException.class,
                () ->
                        banks.saveProperties(
                                bank.reference(),
                                next,
                                new GlyphBanks.Details(details.name(), "locked"),
                                settings,
                                before));
        assertEquals(next, banks.details(bank.reference()));
    }

    @Test
    void confirmingLegacyTypeWritesDeclarationWithoutInferringOtherBanks() throws Exception {
        var untouched = fixture.glyph("untouched", false, null);
        var legacy = fixture.glyph("legacy", false, null);
        var row =
                banks.list().stream()
                        .filter(b -> b.reference().equals(legacy))
                        .findFirst()
                        .orElseThrow();
        fixture.json.writeValue(
                row.root().resolve("studio.asset.json").toFile(),
                Map.of("schema_version", 1, "glyph_bank_specialization", "tileset"));
        row =
                banks.list().stream()
                        .filter(b -> b.reference().equals(legacy))
                        .findFirst()
                        .orElseThrow();
        var details = banks.details(legacy);
        var settings = GlyphBanks.Settings.from(row);
        banks.saveProperties(legacy, details, details, settings, settings);
        assertEquals(
                "tilemap",
                fixture.json
                        .readTree(row.root().resolve("asset.json").toFile())
                        .path("output")
                        .path("metadata")
                        .path("specialization")
                        .asText());
        var other =
                banks.list().stream()
                        .filter(b -> b.reference().equals(untouched))
                        .findFirst()
                        .orElseThrow();
        assertTrue(
                fixture.json
                        .readTree(other.root().resolve("asset.json").toFile())
                        .path("output")
                        .path("metadata")
                        .path("specialization")
                        .isMissingNode());
    }

    @Test
    void typedCreationPersistsTypeAndRejectsChanges() throws Exception {
        var type = p.studio.api.assets.metadata.AssetStudioGlyphSpecialization.UI;
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        banks.createEmpty(
                                "invalid",
                                16,
                                p.studio.api.assets.metadata.AssetStudioGlyphSpecialization.NONE));
        var bank = banks.createEmpty("typed", 16, type);
        assertEquals(type, bank.specialization());
        assertEquals(
                "ui",
                fixture.json
                        .readTree(bank.root().resolve("asset.json").toFile())
                        .path("output")
                        .path("metadata")
                        .path("specialization")
                        .asText());
        var details = banks.details(bank.reference());
        var settings = GlyphBanks.Settings.from(bank);
        var changed =
                new GlyphBanks.Settings(
                        p.studio.api.assets.metadata.AssetStudioGlyphSpecialization.SPRITES,
                        settings.preload(),
                        settings.included(),
                        settings.registered());
        assertThrows(
                IllegalArgumentException.class,
                () -> banks.saveProperties(bank.reference(), details, details, settings, changed));
    }

    @Test
    void authoringAccepts24ColorsAndRejects25() throws Exception {
        var image =
                new java.awt.image.BufferedImage(16, 8, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 8; y++)
            for (int x = 0; x < 16; x++) {
                int count = x < 8 ? 24 : 25;
                int index = (y * 8 + x % 8) % count;
                image.setRGB(x, y, 0xff000000 | (index * 7 << 16) | (index * 3 << 8) | index);
            }
        var file = temp.resolve("palette-limits.png");
        javax.imageio.ImageIO.write(image, "png", file.toFile());
        var source = images.importPng(file, 8);
        source =
                images.saveCrops(
                        source.id(),
                        List.of(
                                new ImageLibrary.Crop(UUID.randomUUID().toString(), 0, 0),
                                new ImageLibrary.Crop(UUID.randomUUID().toString(), 1, 0)));
        var type = p.studio.api.assets.metadata.AssetStudioGlyphSpecialization.SPRITES;
        var bank =
                banks.create(
                        "colors24", source.id(), List.of(source.crops().getFirst().id()), type);
        assertEquals(24, banks.palettes(bank.reference()).getFirst().colors().size());
        var sourceId = source.id();
        var cropId = source.crops().get(1).id();
        assertThrows(
                RuntimeException.class,
                () -> banks.create("colors25", sourceId, List.of(cropId), type));
    }

    @Test
    void spriteBankAcceptsMixedRectangularCrops() throws Exception {
        var image =
                new java.awt.image.BufferedImage(
                        64, 64, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        var file = temp.resolve("rectangular.png");
        javax.imageio.ImageIO.write(image, "png", file.toFile());
        var source = images.importPng(file, 16);
        var first = new ImageLibrary.Crop(UUID.randomUUID().toString(), 0, 0, 32, 48);
        var second = new ImageLibrary.Crop(UUID.randomUUID().toString(), 32, 0, 16, 64);
        source =
                images.confirm(
                        new ImageLibrary.Source(
                                source.id(),
                                source.path(),
                                64,
                                64,
                                16,
                                List.of(first, second),
                                new ImageLibrary.Recipe("png", 1, "free", 16, 16),
                                source.bitmap()));
        var bank =
                banks.create(
                        "mixed",
                        source.id(),
                        List.of(first.id(), second.id()),
                        p.studio.api.assets.metadata.AssetStudioGlyphSpecialization.SPRITES);
        assertEquals(2, banks.entries(bank.reference()).size());
        var sizes = new HashSet<String>();
        for (var entry : banks.entries(bank.reference())) {
            var pixels = javax.imageio.ImageIO.read(bank.root().resolve(entry.path()).toFile());
            sizes.add(pixels.getWidth() + "x" + pixels.getHeight());
        }
        assertEquals(Set.of("32x48", "16x64"), sizes);
        var ui =
                banks.create(
                        "mixed_ui",
                        source.id(),
                        List.of(first.id(), second.id()),
                        p.studio.api.assets.metadata.AssetStudioGlyphSpecialization.UI);
        assertEquals(2, banks.entries(ui.reference()).size());
        var sourceId = source.id();
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        banks.create(
                                "mixed_map",
                                sourceId,
                                List.of(first.id(), second.id()),
                                p.studio.api.assets.metadata.AssetStudioGlyphSpecialization
                                        .TILESET));
    }

    @Test
    void tilemaps64And128SurviveReload() throws Exception {
        for (int size : List.of(64, 128)) {
            var image =
                    new java.awt.image.BufferedImage(
                            size, size, java.awt.image.BufferedImage.TYPE_INT_ARGB);
            image.setRGB(size - 1, size - 1, 0xff123456);
            var file = temp.resolve("map" + size + ".png");
            javax.imageio.ImageIO.write(image, "png", file.toFile());
            var source = images.importPng(file, size);
            source =
                    images.saveCrops(
                            source.id(),
                            List.of(new ImageLibrary.Crop(UUID.randomUUID().toString(), 0, 0)));
            var bank =
                    banks.create(
                            "map" + size,
                            source.id(),
                            List.of(source.crops().getFirst().id()),
                            p.studio.api.assets.metadata.AssetStudioGlyphSpecialization.TILESET);
            var reopened =
                    banks.list().stream()
                            .filter(b -> b.reference().equals(bank.reference()))
                            .findFirst()
                            .orElseThrow();
            assertEquals(size, reopened.tileSize());
            assertEquals(
                    p.studio.api.assets.metadata.AssetStudioGlyphSpecialization.TILESET,
                    reopened.specialization());
            var entry = banks.entries(reopened.reference()).getFirst();
            var pixels = javax.imageio.ImageIO.read(reopened.root().resolve(entry.path()).toFile());
            assertEquals(size, pixels.getWidth());
            assertEquals(size, pixels.getHeight());
            assertEquals(0xff123456, pixels.getRGB(size - 1, size - 1));
        }
    }

    @Test
    void ownershipBatchDetectsChangedDependencies() throws Exception {
        var owner = fixture.glyph("owner", false);
        var dependency = fixture.glyph("dependency", false);
        var summaries = fixture.catalog.list(fixture.project, false);
        var dependencyRoot =
                summaries.stream()
                        .filter(a -> a.reference().equals(dependency))
                        .findFirst()
                        .orElseThrow()
                        .root();
        var output = Files.createDirectories(fixture.root.resolve(".studio/generated"));
        Files.writeString(output.resolve("one.txt"), "one");
        Files.writeString(output.resolve("two.txt"), "two");
        var graph = new AssetOwnershipGraph(AssetBatchJson.mapper(fixture.json), fixture.catalog);
        var one =
                new AssetBatches.Ownership(
                        owner, ".studio/generated/one.txt", "test", List.of(dependency), false);
        var two =
                new AssetBatches.Ownership(
                        owner, ".studio/generated/two.txt", "test", List.of(dependency), false);
        graph.update(fixture.project, List.of(one, two));
        assertTrue(graph.list(fixture.project).stream().noneMatch(AssetBatches.Ownership::stale));
        Files.writeString(dependencyRoot.resolve("external-change.txt"), "changed");
        assertTrue(graph.list(fixture.project).stream().allMatch(AssetBatches.Ownership::stale));
    }

    @Test
    void targetedBankReadsFollowExternalChanges() throws Exception {
        fixture.glyph("targeted", false);
        var summary =
                fixture.catalog.list(fixture.project, false).stream()
                        .filter(a -> a.root().getFileName().toString().equals("targeted"))
                        .findFirst()
                        .orElseThrow();
        var reference = summary.reference();
        var original = summary.root();
        var disk =
                new FileAssetBatchWorkspace(
                        fixture.json, fixture.packer.workspaceService(), ignored -> null);
        assertEquals("targeted", disk.glyphDetails(fixture.project, reference).name());
        assertFalse(disk.glyphBankLocked(fixture.project, reference));
        var details = original.resolve("asset-details.studio.json");
        fixture.json.writeValue(
                details.toFile(),
                Map.of("version", 1, "name", "targeted", "description", "external"));
        assertEquals("external", disk.glyphDetails(fixture.project, reference).description());
        disk.setGlyphBankLocked(fixture.project, reference, true);
        assertTrue(disk.glyphBankLocked(fixture.project, reference));
        disk.setGlyphBankLocked(fixture.project, reference, false);
        var manifest = original.resolve("asset.json");
        var bytes = Files.readAllBytes(manifest);
        var invalid = (com.fasterxml.jackson.databind.node.ObjectNode) fixture.json.readTree(bytes);
        invalid.put("type", "scene_bank");
        fixture.json.writeValue(manifest.toFile(), invalid);
        assertThrows(
                NoSuchElementException.class, () -> disk.glyphDetails(fixture.project, reference));
        Files.write(manifest, bytes);
        if (reference.isAssetIdReference()) {
            var destination = original.resolveSibling("targeted_moved");
            Files.move(original, destination);
            var registryFile = fixture.root.resolve("assets/.prometeu/index.json");
            var registry =
                    (com.fasterxml.jackson.databind.node.ObjectNode)
                            fixture.json.readTree(registryFile.toFile());
            for (var entry : registry.withArray("assets"))
                if (entry.path("asset_id").asInt() == Integer.parseInt(reference.rawValue()))
                    ((com.fasterxml.jackson.databind.node.ObjectNode) entry)
                            .put(
                                    "root",
                                    fixture.root
                                            .resolve("assets")
                                            .relativize(destination)
                                            .toString()
                                            .replace('\\', '/'));
            fixture.json.writeValue(registryFile.toFile(), registry);
            assertEquals("targeted_moved", disk.glyphDetails(fixture.project, reference).name());
        }
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        disk.glyphDetails(
                                fixture.project,
                                AssetReference.forRelativeAssetRoot("../outside")));
        assertThrows(
                NoSuchElementException.class,
                () -> disk.glyphDetails(fixture.project, AssetReference.of("asset:id:01")));
    }

    @Test
    void lightweightCompositionsMatchTheDetailedCatalogAfterExternalFileChanges() throws Exception {
        var image = source();
        var bank =
                banks.create(
                        "projection",
                        image.id(),
                        image.crops().stream().map(ImageLibrary.Crop::id).toList());
        var root = fixture.root;
        var paths = banks.entries(bank.reference());
        for (var entry : paths) {
            var crop =
                    image.crops().stream()
                            .filter(c -> c.id().equals(entry.cropId()))
                            .findFirst()
                            .orElseThrow();
            assertEquals("floresta.png · " + crop.column() + ", " + crop.row(), entry.label());
        }
        Files.delete(bank.root().resolve(paths.getFirst().path()));
        fixture.glyph("other", false);
        var expected =
                authoring.inspectGlyphBanks(root, null).stream()
                        .map(GlyphBanks.Composition::from)
                        .toList();
        assertEquals(
                expected.stream().map(GlyphBanks.Composition::selectedFiles).toList(),
                authoring.glyphBankCompositions(root, null).stream()
                        .map(GlyphBanks.Composition::selectedFiles)
                        .toList());
        var actual =
                banks.list().stream()
                        .filter(row -> row.reference().equals(bank.reference()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(paths.size() - 1, actual.used());
    }

    @Test
    void invalidIncludedBankRejectsPropertyChangesTogether() throws Exception {
        var image = source();
        var bank = banks.create("broken", image.id(), List.of(image.crops().getFirst().id()));
        var entry = banks.entries(bank.reference()).getFirst();
        Files.delete(bank.root().resolve(entry.path()));
        var row =
                banks.list().stream()
                        .filter(b -> b.reference().equals(bank.reference()))
                        .findFirst()
                        .orElseThrow();
        var before = GlyphBanks.Settings.from(row);
        var original = banks.details(row.reference());
        var after = new GlyphBanks.Settings(before.specialization(), !before.preload(), true, true);
        assertThrows(
                IllegalStateException.class,
                () ->
                        banks.saveProperties(
                                row.reference(),
                                original,
                                new GlyphBanks.Details(original.name(), "must roll back"),
                                before,
                                after));
        assertEquals(original, banks.details(row.reference()));
        assertEquals(
                before,
                GlyphBanks.Settings.from(
                        banks.list().stream()
                                .filter(b -> b.reference().equals(row.reference()))
                                .findFirst()
                                .orElseThrow()));
    }

    @Test
    void glyphBankSnapshotReflectsExternalChangesAndMatchesIndividualDetails() throws Exception {
        var ref = fixture.glyph("snapshot", false);
        var root = fixture.root;
        var before =
                authoring.inspectGlyphBanks(root, null).stream()
                        .filter(d -> d.summary().reference().equals(ref))
                        .findFirst()
                        .orElseThrow();
        var path = before.summary().root().resolve("asset.json");
        var manifest =
                (com.fasterxml.jackson.databind.node.ObjectNode)
                        fixture.json.readTree(path.toFile());
        manifest.put("name", "Externally renamed");
        fixture.json.writeValue(path.toFile(), manifest);
        var batch =
                authoring.inspectGlyphBanks(root, null).stream()
                        .filter(d -> d.summary().reference().equals(ref))
                        .findFirst()
                        .orElseThrow();
        var individual = authoring.inspect(root, null, ref);
        assertEquals("Externally renamed", batch.summary().name());
        assertEquals(individual.summary(), batch.summary());
        assertEquals(individual.metadataFields(), batch.metadataFields());
        assertEquals(
                individual.bankComposition().selectedFiles(),
                batch.bankComposition().selectedFiles());
    }

    @Test
    void studioAtlasMovesAndSwapsWithoutChangingCartridgeIndices() throws Exception {
        var image = source();
        var ids = image.crops().stream().map(ImageLibrary.Crop::id).toList();
        var bank = banks.create("atlas", image.id(), ids);
        var before = banks.entries(bank.reference());
        var manifest = Files.readAllBytes(bank.root().resolve("asset.json"));
        var first = before.getFirst().id();
        var second = before.get(1).id();
        banks.moveSlot(bank.reference(), first, 0, 45);
        var slots = banks.positions(bank.reference(), before);
        assertEquals(45, slots.get(first));
        assertEquals(1, slots.get(second));
        banks.moveSlot(bank.reference(), first, 45, 1);
        slots = banks.positions(bank.reference(), before);
        assertEquals(1, slots.get(first));
        assertEquals(45, slots.get(second));
        assertThrows(
                IllegalStateException.class, () -> banks.moveSlot(bank.reference(), first, 0, 2));
        assertArrayEquals(manifest, Files.readAllBytes(bank.root().resolve("asset.json")));
        assertEquals(before, banks.entries(bank.reference()));
        assertEquals(slots, banks.positions(bank.reference(), banks.entries(bank.reference())));
    }

    @Test
    void atlasSavePublishesTheWholeDraftAndRejectsStaleOrInvalidPositions() throws Exception {
        var image = source();
        var bank =
                banks.create(
                        "draft",
                        image.id(),
                        image.crops().stream().map(ImageLibrary.Crop::id).toList());
        var entries = banks.entries(bank.reference());
        var baseline = banks.positions(bank.reference(), entries);
        var draft = new LinkedHashMap<>(baseline);
        draft.put(entries.getFirst().id(), 5000);
        draft.put(entries.get(1).id(), 51);
        var manifest = Files.readAllBytes(bank.root().resolve("asset.json"));
        banks.savePositions(bank.reference(), baseline, draft);
        assertEquals(draft, banks.positions(bank.reference(), entries));
        assertArrayEquals(manifest, Files.readAllBytes(bank.root().resolve("asset.json")));
        assertThrows(
                IllegalStateException.class,
                () -> banks.savePositions(bank.reference(), baseline, draft));
        var invalid = new LinkedHashMap<>(draft);
        invalid.put(entries.getFirst().id(), 51);
        assertThrows(
                IllegalArgumentException.class,
                () -> banks.savePositions(bank.reference(), draft, invalid));
        assertEquals(draft, banks.positions(bank.reference(), entries));
    }

    @Test
    void openingAtlasPersistsMigrationBeforeLaterAdditions() throws Exception {
        var image = source();
        var bank =
                banks.create(
                        "migration",
                        image.id(),
                        image.crops().stream().map(ImageLibrary.Crop::id).toList());
        var entries = banks.entries(bank.reference());
        var positions = banks.positions(bank.reference(), entries);
        var file = bank.root().resolve(StudioGlyphLayout.FILE);
        assertEquals(2, fixture.json.readTree(file.toFile()).path("version").asInt());
        var extended = new ArrayList<>(entries);
        for (int i = entries.size(); i < 300; i++)
            extended.add(new GlyphBanks.Entry("new-" + i, i, "new-" + i + ".png", null, null, ""));
        var after = StudioGlyphLayout.read(fixture.json, bank.root(), extended, 4096);
        positions.forEach((id, slot) -> assertEquals(slot, after.get(id)));
    }

    @Test
    void openingLockedLegacyAtlasDoesNotWriteMigration() throws Exception {
        var image = source();
        var bank =
                banks.create(
                        "locked-migration", image.id(), List.of(image.crops().getFirst().id()));
        var entries = banks.entries(bank.reference());
        var file = bank.root().resolve(StudioGlyphLayout.FILE);
        fixture.json.writeValue(
                file.toFile(), Map.of("version", 1, "slots", Map.of(entries.getFirst().id(), 0)));
        var before = Files.readAllBytes(file);
        banks.setLocked(bank.reference(), true);
        assertEquals(0, banks.positions(bank.reference(), entries).get(entries.getFirst().id()));
        assertArrayEquals(before, Files.readAllBytes(file));
        banks.setLocked(bank.reference(), false);
        banks.positions(bank.reference(), entries);
        assertEquals(2, fixture.json.readTree(file.toFile()).path("version").asInt());
    }

    @Test
    void pixelLayoutMigrationRespectsLockAndRejectsStaleEdits() throws Exception {
        var image = source();
        var bank = banks.create("pixel-layout", image.id(), List.of(image.crops().getFirst().id()));
        var entries = banks.entries(bank.reference());
        var id = entries.getFirst().id();
        var file = bank.root().resolve(StudioGlyphLayout.FILE);
        fixture.json.writeValue(file.toFile(), Map.of("version", 1, "slots", Map.of(id, 0)));
        var before = Files.readAllBytes(file);
        banks.setLocked(bank.reference(), true);
        var initial = banks.positionsPixels(bank.reference(), entries);
        assertArrayEquals(before, Files.readAllBytes(file));
        var moved = Map.of(id, new GlyphBanks.Point(37, 53));
        var paths = entries.stream().map(GlyphBanks.Entry::path).toList();
        assertThrows(
                IllegalStateException.class,
                () ->
                        banks.saveAtlasPixels(
                                bank.reference(),
                                paths,
                                Map.of(),
                                initial,
                                moved,
                                uses -> Map.of()));
        banks.setLocked(bank.reference(), false);
        assertEquals(initial, banks.positionsPixels(bank.reference(), entries));
        assertEquals(3, fixture.json.readTree(file.toFile()).path("version").asInt());
        var manifest = Files.readAllBytes(bank.root().resolve("asset.json"));
        assertTrue(
                banks.saveAtlasPixels(
                        bank.reference(), paths, Map.of(), initial, moved, uses -> Map.of()));
        assertArrayEquals(manifest, Files.readAllBytes(bank.root().resolve("asset.json")));
        assertEquals(moved, banks.positionsPixels(bank.reference(), entries));
        assertThrows(
                IllegalStateException.class,
                () ->
                        banks.saveAtlasPixels(
                                bank.reference(),
                                paths,
                                Map.of(),
                                initial,
                                moved,
                                uses -> Map.of()));
    }

    @Test
    void pixelAtlasCopiesPublishTransactionally() throws Exception {
        var image = source();
        var bank =
                banks.create(
                        "pixel-copy",
                        image.id(),
                        List.of(image.crops().getFirst().id()),
                        p.studio.api.assets.metadata.AssetStudioGlyphSpecialization.SPRITES);
        var entries = banks.entries(bank.reference());
        var tile = entries.getFirst();
        var baseline = banks.positionsPixels(bank.reference(), entries);
        var copyPath = "copy-" + UUID.randomUUID() + ".png";
        var copyId =
                "art-"
                        + UUID.nameUUIDFromBytes(
                                        copyPath.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                                .toString()
                                .replace("-", "");
        var draft = new LinkedHashMap<>(baseline);
        draft.put(copyId, new GlyphBanks.Point(256, 0));
        assertTrue(
                banks.saveAtlasPixels(
                        bank.reference(),
                        List.of(tile.path(), copyPath),
                        Map.of(copyPath, tile.path()),
                        baseline,
                        draft,
                        uses -> Map.of()));
        assertEquals(
                draft, banks.positionsPixels(bank.reference(), banks.entries(bank.reference())));
        assertTrue(Files.exists(bank.root().resolve(copyPath)));
    }

    @Test
    void legacyAtlasMutationPreservesPixelLayout() throws Exception {
        var image = source();
        var bank =
                banks.create(
                        "legacy-pixel",
                        image.id(),
                        image.crops().stream().map(ImageLibrary.Crop::id).toList());
        var entries = banks.entries(bank.reference());
        var baseline = banks.positionsPixels(bank.reference(), entries);
        var offset = new LinkedHashMap<>(baseline);
        var first = entries.getFirst().id();
        offset.put(first, new GlyphBanks.Point(201, 201));
        var paths = entries.stream().map(GlyphBanks.Entry::path).toList();
        assertTrue(
                banks.saveAtlasPixels(
                        bank.reference(), paths, Map.of(), baseline, offset, uses -> Map.of()));
        var slots = banks.positions(bank.reference(), entries);
        var draft = new LinkedHashMap<>(slots);
        var second = entries.get(1).id();
        draft.put(second, 500);
        banks.saveAtlas(bank.reference(), paths, Map.of(), slots, draft);
        var after = banks.positionsPixels(bank.reference(), entries);
        assertEquals(offset.get(first), after.get(first));
        assertEquals(
                3,
                fixture.json
                        .readTree(bank.root().resolve(StudioGlyphLayout.FILE).toFile())
                        .path("version")
                        .asInt());
    }

    @Test
    void pixelAtlasRemovalPublishesWithoutStagingTheProject() throws Exception {
        var image = source();
        var bank =
                banks.create(
                        "pixel-remove",
                        image.id(),
                        image.crops().stream().map(ImageLibrary.Crop::id).toList());
        var entries = banks.entries(bank.reference());
        var baseline = banks.positionsPixels(bank.reference(), entries);
        var kept = entries.subList(1, entries.size());
        var draft = new LinkedHashMap<>(baseline);
        draft.remove(entries.getFirst().id());
        var batches = fixture.root.resolve(".studio/asset-batches");
        java.util.Set<Path> before;
        try (var stream = Files.list(batches)) {
            before = stream.collect(java.util.stream.Collectors.toSet());
        }
        assertTrue(
                banks.saveAtlasPixels(
                        bank.reference(),
                        kept.stream().map(GlyphBanks.Entry::path).toList(),
                        Map.of(),
                        baseline,
                        draft,
                        uses -> Map.of()));
        assertEquals(
                draft, banks.positionsPixels(bank.reference(), banks.entries(bank.reference())));
        try (var stream = Files.list(batches)) {
            assertEquals(before, stream.collect(java.util.stream.Collectors.toSet()));
        }
    }

    @Test
    void assetDetailsPersistAndRejectConcurrentEdits() throws Exception {
        var image = source();
        var bank = banks.create("details", image.id(), List.of(image.crops().getFirst().id()));
        var before = banks.details(bank.reference());
        var manifest = Files.readAllBytes(bank.root().resolve("asset.json"));
        var changed = new GlyphBanks.Details(before.name(), "Terreno da floresta\nUso no mapa");
        banks.saveDetails(bank.reference(), before, changed);
        assertEquals(changed, banks.details(bank.reference()));
        assertThrows(
                IllegalStateException.class,
                () ->
                        banks.saveDetails(
                                bank.reference(), before, new GlyphBanks.Details("Other", "")));
        assertArrayEquals(manifest, Files.readAllBytes(bank.root().resolve("asset.json")));
    }

    @Test
    void lockedBankRejectsAtlasAndCompositionChangesUntilUnlocked() throws Exception {
        var image = source();
        var ids = image.crops().stream().map(ImageLibrary.Crop::id).toList();
        var bank = banks.create("locked", image.id(), List.of(ids.getFirst()));
        var entries = banks.entries(bank.reference());
        var before = banks.positions(bank.reference(), entries);
        banks.setLocked(bank.reference(), true);
        assertTrue(banks.locked(bank.reference()));
        var next = new LinkedHashMap<>(before);
        next.put(entries.getFirst().id(), 10);
        assertThrows(
                IllegalStateException.class,
                () -> banks.savePositions(bank.reference(), before, next));
        assertThrows(
                IllegalStateException.class,
                () -> banks.append(bank.reference(), image.id(), List.of(ids.get(1))));
        assertFalse(
                fixture.commands
                        .applyBankComposition(
                                fixture.project,
                                bank.reference(),
                                entries.stream().map(GlyphBanks.Entry::path).toList())
                        .success());
        assertTrue(
                banks.destinations(image.id(), List.of(ids.get(1))).stream()
                        .noneMatch(b -> b.reference().equals(bank.reference())));
        banks.setLocked(bank.reference(), false);
        banks.savePositions(bank.reference(), before, next);
        assertEquals(next, banks.positions(bank.reference(), entries));
    }

    @Test
    void createsWholeSelectionKeepsTwoBankLinksAndReimportsStableIds() throws Exception {
        var s = source();
        var ids = s.crops().stream().map(ImageLibrary.Crop::id).toList();
        var first = banks.create("forest", s.id(), ids);
        assertEquals(4, first.used());
        assertFalse(first.included());
        var second = banks.create("garden", s.id(), List.of(ids.getFirst()));
        assertEquals(2, banks.uses(s.id()).size());
        var original = banks.entries(first.reference());
        var order = new ArrayList<>(original);
        Collections.reverse(order);
        banks.reorder(first.reference(), order.stream().map(GlyphBanks.Entry::path).toList());
        assertEquals(
                order.stream().map(GlyphBanks.Entry::id).toList(),
                banks.entries(first.reference()).stream().map(GlyphBanks.Entry::id).toList());
        var path = images.origin(s.id());
        var image = javax.imageio.ImageIO.read(path.toFile());
        image.setRGB(0, 0, 0xff444444);
        javax.imageio.ImageIO.write(image, "png", path.toFile());
        banks.reimport(s.id());
        assertEquals(
                order.stream().map(GlyphBanks.Entry::id).toList(),
                banks.entries(first.reference()).stream().map(GlyphBanks.Entry::id).toList());
        for (var bank : List.of(first, second)) {
            var entry =
                    banks.entries(bank.reference()).stream()
                            .filter(e -> ids.getFirst().equals(e.cropId()))
                            .findFirst()
                            .orElseThrow();
            assertEquals(
                    0xff444444,
                    javax.imageio.ImageIO.read(bank.root().resolve(entry.path()).toFile())
                            .getRGB(0, 0));
        }
        banks.include(first.reference(), true);
        assertTrue(
                banks.list().stream()
                        .filter(b -> b.reference().equals(first.reference()))
                        .findFirst()
                        .orElseThrow()
                        .included());
    }

    @Test
    void confirmedPixelsWorkWithoutOriginAndFailedReimportKeepsWholeState() throws Exception {
        var source = source();
        var ids = source.crops().stream().map(ImageLibrary.Crop::id).toList();
        var first = banks.create("forest", source.id(), ids);
        var before = images.list();
        var path = images.origin(source.id());
        var original = Files.readAllBytes(path);
        var image = javax.imageio.ImageIO.read(path.toFile());
        image.setRGB(0, 0, 0xff444444);
        javax.imageio.ImageIO.write(image, "png", path.toFile());
        var second = banks.create("garden", source.id(), List.of(ids.getFirst()));
        var entry = banks.entries(second.reference()).getFirst();
        assertEquals(
                0xff207040,
                javax.imageio.ImageIO.read(second.root().resolve(entry.path()).toFile())
                        .getRGB(0, 0));
        // A missing used crop rejects the entire import, including the bitmap record.
        var draft = images.preview(path, source.id(), source.recipe(), List.of());
        var batches = fixture.root.resolve(".studio/asset-batches");
        long count;
        try (var dirs = Files.list(batches)) {
            count = dirs.count();
        }
        var conflict = assertThrows(GlyphBanks.CropInUse.class, () -> banks.confirmImport(draft));
        assertTrue(conflict.bankAddress().startsWith("assets.glyph."));
        try (var dirs = Files.list(batches)) {
            assertEquals(count, dirs.count());
        }
        assertEquals(before, images.list());
        assertEquals(
                0xff207040,
                javax.imageio.ImageIO.read(second.root().resolve(entry.path()).toFile())
                        .getRGB(0, 0));
        Files.delete(path);
        var third = banks.create("offline", source.id(), List.of(ids.getFirst()));
        assertEquals(1, third.used());
        assertThrows(RuntimeException.class, () -> banks.reimport(source.id()));
        assertEquals(before, images.list());
        var relocated = temp.resolve("relocated.png");
        Files.write(relocated, original);
        images.relocate(source.id(), relocated);
        banks.reimport(source.id());
        assertEquals(
                ids, images.list().getFirst().crops().stream().map(ImageLibrary.Crop::id).toList());
    }

    @Test
    void freeSquaresKeepOriginalGeometryAndOnlyCompatibleDestinations() throws Exception {
        var original = source();
        var file = images.origin(original.id());
        var small = new ImageLibrary.Crop(UUID.randomUUID().toString(), 1, 1, 16, 16);
        var otherSize = new ImageLibrary.Crop(UUID.randomUUID().toString(), 17, 1, 8, 8);
        var draft =
                images.preview(
                        file,
                        original.id(),
                        new ImageLibrary.Recipe("png", 1, "free", 16, 16),
                        List.of(small, otherSize));
        banks.confirmImport(draft);
        var bank = banks.create("free", draft.id(), List.of(small.id()));
        assertFalse(banks.destinations(draft.id(), List.of(small.id())).isEmpty());
        assertTrue(banks.destinations(draft.id(), List.of(otherSize.id())).isEmpty());
        assertTrue(banks.canCreate(draft.id(), List.of(otherSize.id())));
        assertEquals(
                16,
                javax.imageio.ImageIO.read(
                                bank.root()
                                        .resolve(banks.entries(bank.reference()).getFirst().path())
                                        .toFile())
                        .getWidth());
    }

    @Test
    void migratesLegacyLibraryWithExistingBankLinksAndKeepsAllIdentities() throws Exception {
        var source = source();
        var ids = source.crops().stream().map(ImageLibrary.Crop::id).toList();
        var bank = banks.create("legacy", source.id(), ids);
        var before = banks.entries(bank.reference());
        var original = images.origin(source.id());
        var copy = fixture.root.resolve("assets/legacy-sheet.png");
        Files.copy(original, copy);
        var bytes = Files.readAllBytes(copy);
        fixture.json.writeValue(
                fixture.root.resolve("assets/.library/" + source.id() + ".json").toFile(),
                new ImageLibrary.Source(
                        source.id(), "legacy-sheet.png", 32, 32, 16, source.crops()));
        var migrated = new FileImageLibrary(fixture.root, path -> () -> {}).list().getFirst();
        assertEquals(source.id(), migrated.id());
        assertEquals(source.crops(), migrated.crops());
        assertEquals(
                before.stream().map(GlyphBanks.Entry::id).toList(),
                banks.entries(bank.reference()).stream().map(GlyphBanks.Entry::id).toList());
        assertEquals(
                ids,
                banks.entries(bank.reference()).stream().map(GlyphBanks.Entry::cropId).toList());
        assertArrayEquals(bytes, Files.readAllBytes(copy));
        assertEquals(1, banks.uses(source.id()).size());
    }

    private GlyphBanks.Bank filled(String name, int count) throws Exception {
        var reference = fixture.glyph(name, false);
        var paths = new ArrayList<String>();
        var folder = fixture.root.resolve("assets").resolve(name);
        var image =
                new java.awt.image.BufferedImage(
                        128, 128, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 128; y++) for (int x = 0; x < 128; x++) image.setRGB(x, y, 0xffff0000);
        javax.imageio.ImageIO.write(image, "png", folder.resolve("red.png").toFile());
        assertTrue(
                fixture.commands
                        .updateContract(
                                fixture.project,
                                reference,
                                false,
                                "NONE",
                                Map.of(),
                                Map.of("tile_size", "128x128", "specialization", "tilemap"))
                        .success());
        for (int i = 0; i < count; i++) {
            String path = "tile" + i + ".png";
            Files.copy(folder.resolve("red.png"), folder.resolve(path));
            paths.add(path);
        }
        fixture.catalog.list(fixture.project, false);
        assertTrue(
                fixture.commands.applyBankComposition(fixture.project, reference, paths).success());
        return banks.list().stream()
                .filter(b -> b.reference().equals(reference))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void cachedChoicesReflectCompositionLockAndExplicitRefresh() throws Exception {
        var source = source();
        var ids = source.crops().stream().map(ImageLibrary.Crop::id).toList();
        var bank = banks.createEmpty("markers", 16);
        var first = banks.choices(source, ids);
        assertEquals(List.of(bank), first.destinations());
        assertTrue(first.uses().isEmpty());
        banks.append(bank.reference(), source.id(), List.of(ids.getFirst()));
        var appended = banks.choices(source, ids);
        assertEquals(1, appended.uses().getFirst().used());
        assertEquals(appended.destinations(), banks.hierarchy());
        banks.setLocked(bank.reference(), true);
        assertTrue(banks.choices(source, ids).destinations().isEmpty());
        assertEquals(appended.uses(), banks.choices(source, List.of()).uses());
        banks.setLocked(bank.reference(), false);
        assertEquals(appended, banks.choices(source, ids));
        GlyphBankLock.write(fixture.json, fixture.root, bank.root(), true);
        banks.list();
        assertTrue(banks.choices(source, ids).destinations().isEmpty());
    }

    @Test
    void destinationsTrackWholeBatchAndOverfillLeavesNoPartialEntries() throws Exception {
        var image =
                new java.awt.image.BufferedImage(
                        256, 256, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        var path = temp.resolve("large-source.png");
        javax.imageio.ImageIO.write(image, "png", path.toFile());
        var s = images.importPng(path, 128);
        var crops =
                List.of(
                        new ImageLibrary.Crop(UUID.randomUUID().toString(), 0, 0),
                        new ImageLibrary.Crop(UUID.randomUUID().toString(), 1, 0),
                        new ImageLibrary.Crop(UUID.randomUUID().toString(), 0, 1),
                        new ImageLibrary.Crop(UUID.randomUUID().toString(), 1, 1));
        s = images.saveCrops(s.id(), crops);
        var ids = s.crops().stream().map(ImageLibrary.Crop::id).toList();
        var four = filled("four", 12);
        var three = filled("three", 13);
        var large = fixture.glyph("large", false);
        var largeImage =
                new java.awt.image.BufferedImage(
                        32, 32, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 32; y++)
            for (int x = 0; x < 32; x++) largeImage.setRGB(x, y, 0xffff0000);
        javax.imageio.ImageIO.write(
                largeImage, "png", fixture.root.resolve("assets/large/red.png").toFile());
        var update =
                fixture.commands.updateContract(
                        fixture.project,
                        large,
                        false,
                        "NONE",
                        Map.of(),
                        Map.of("tile_size", "32x32", "specialization", "tilemap"));
        assertTrue(update.success(), update.toString());
        var choices = banks.choices(s, ids);
        assertEquals(
                Set.of(four.reference(), three.reference()),
                choices.destinations().stream()
                        .map(GlyphBanks.Bank::reference)
                        .collect(java.util.stream.Collectors.toSet()));
        assertEquals(Set.of(four.reference(), three.reference()), choices.unmeasuredDestinations());
        assertEquals(2, banks.destinations(s.id(), ids.subList(0, 3)).size());
        var old = banks.entries(four.reference());
        var paths = new ArrayList<>(old.stream().map(GlyphBanks.Entry::path).toList());
        Files.copy(four.root().resolve("red.png"), four.root().resolve("extra.png"));
        paths.add("extra.png");
        fixture.catalog.list(fixture.project, false);
        assertTrue(
                fixture.commands
                        .applyBankComposition(fixture.project, four.reference(), paths)
                        .success());
        var sourceId = s.id();
        assertThrows(
                IllegalStateException.class, () -> banks.append(four.reference(), sourceId, ids));
        assertEquals(13, banks.entries(four.reference()).size());
        try (var files = Files.list(four.root())) {
            assertFalse(files.anyMatch(f -> f.getFileName().toString().startsWith("lib-")));
        }
    }

    @Test
    void fourEightPixelCropsCanBeAddedToAndRemovedFromSignals() throws Exception {
        var original = source();
        var crops = new ArrayList<ImageLibrary.Crop>();
        for (int i = 0; i < 4; i++)
            crops.add(new ImageLibrary.Crop(UUID.randomUUID().toString(), i * 8, 8, 8, 8));
        var sheet =
                images.preview(
                        images.origin(original.id()),
                        original.id(),
                        new ImageLibrary.Recipe("png", 1, "free", 8, 8),
                        crops);
        banks.editImport(original, sheet);
        var bank = banks.createEmpty("signals", 8);
        var ids = crops.stream().map(ImageLibrary.Crop::id).toList();
        banks.append(bank.reference(), sheet.id(), ids);
        var entries = banks.entries(bank.reference());
        assertEquals(ids, entries.stream().map(GlyphBanks.Entry::cropId).toList());
        assertTrue(
                banks.saveAtlas(
                        bank.reference(),
                        List.of(),
                        Map.of(),
                        banks.positions(bank.reference(), entries),
                        Map.of(),
                        uses -> {
                            throw new AssertionError("Unexpected consumer: " + uses);
                        }));
        assertTrue(banks.entries(bank.reference()).isEmpty());
        assertTrue(banks.cropUses(sheet.id()).isEmpty());
    }

    @Test
    void agentGrantBlocksManualBankReorderWhileBudgetRemainsReadable() throws Exception {
        var image = source();
        var bank =
                banks.create(
                        "forest",
                        image.id(),
                        image.crops().stream().map(ImageLibrary.Crop::id).toList());
        var entries = banks.entries(bank.reference());
        var reversed = new ArrayList<>(entries);
        Collections.reverse(reversed);
        var before = authoring.budget(fixture.root, null);
        assertTrue(
                automation.grant(false).toCompletableFuture().get(10, TimeUnit.SECONDS).success());
        var task = automation.acquire().task();
        assertNotNull(task);
        assertEquals(before, authoring.budget(fixture.root, task.value()));
        assertThrows(
                p.studio.api.automation.ControlDeniedException.class,
                () ->
                        banks.reorder(
                                bank.reference(),
                                reversed.stream().map(GlyphBanks.Entry::path).toList()));
        assertTrue(automation.reclaim().toCompletableFuture().get(10, TimeUnit.SECONDS).success());
        assertEquals(entries, banks.entries(bank.reference()));
        banks.reorder(bank.reference(), reversed.stream().map(GlyphBanks.Entry::path).toList());
        assertEquals(
                reversed.stream().map(GlyphBanks.Entry::path).toList(),
                banks.entries(bank.reference()).stream().map(GlyphBanks.Entry::path).toList());
    }

    @Test
    void reorderPreservesSceneCellAndRemovalPointsAtItsConsumer() throws Exception {
        var s = source();
        var ids = s.crops().stream().map(ImageLibrary.Crop::id).toList();
        var bank =
                banks.create(
                        "forest",
                        s.id(),
                        ids,
                        p.studio.api.assets.metadata.AssetStudioGlyphSpecialization.TILESET);
        var scene = fixture.scene("map", bank.reference(), false);
        var folder = fixture.root.resolve("assets/map");
        var path = folder.resolve("scene-bank.studio.json");
        var document = fixture.json.readTree(path.toFile());
        var layer = (com.fasterxml.jackson.databind.node.ObjectNode) document.path("layers").get(0);
        layer.put("enabled", true);
        var cell = layer.putArray("tiles").addObject();
        cell.put("active", true);
        cell.put("glyph_id", 0);
        cell.put("palette_id", 0);
        cell.put("flip_x", false);
        cell.put("flip_y", false);
        fixture.json.writeValue(path.toFile(), document);
        var metadata = new p.studio.core.assets.metadata.AssetStudioMetadataService(fixture.json);
        new p.studio.core.assets.scene.SceneBankWorkflowService(fixture.catalog, fixture.json)
                .writeComposition(
                        fixture.project,
                        folder,
                        metadata.read(folder, AssetFamily.SCENE_BANK).sceneBankMetadata());
        assertTrue(
                banks.consumers(bank.reference()).stream()
                        .anyMatch(u -> u.location().contains("layer 1, cell (0,0)")));
        banks.include(bank.reference(), true);
        var before = banks.entries(bank.reference());
        var order = new ArrayList<>(before);
        Collections.reverse(order);
        banks.reorder(bank.reference(), order.stream().map(GlyphBanks.Entry::path).toList());
        assertEquals(
                before.getFirst().index(),
                fixture.json.readTree(path.toFile()).at("/layers/0/tiles/0/glyph_id").intValue());
        var failure =
                assertThrows(
                        IllegalStateException.class,
                        () ->
                                banks.reorder(
                                        bank.reference(),
                                        order.stream()
                                                .filter(e -> !e.id().equals(before.getFirst().id()))
                                                .map(GlyphBanks.Entry::path)
                                                .toList()));
        assertTrue(
                failure.getMessage().contains("scene-bank.studio.json — layer 1, cell (0,0)"),
                failure.getMessage());
        assertEquals(4, banks.entries(bank.reference()).size());
        var current = banks.entries(bank.reference());
        var positions = banks.positions(bank.reference(), current);
        var kept = current.stream().filter(e -> !e.id().equals(before.getFirst().id())).toList();
        var next = new LinkedHashMap<>(positions);
        next.remove(before.getFirst().id());
        assertThrows(
                IllegalStateException.class,
                () ->
                        banks.saveAtlas(
                                bank.reference(),
                                kept.stream().map(GlyphBanks.Entry::path).toList(),
                                Map.of(),
                                positions,
                                next));
        assertEquals(current, banks.entries(bank.reference()));
        var paths = kept.stream().map(GlyphBanks.Entry::path).toList();
        assertFalse(
                banks.saveAtlas(
                        bank.reference(),
                        paths,
                        Map.of(),
                        positions,
                        next,
                        uses -> {
                            assertEquals(1, uses.size());
                            assertEquals(before.getFirst().id(), uses.getFirst().entryId());
                            assertTrue(uses.getFirst().location().endsWith("layer 1, cell (0,0)"));
                            return Map.of();
                        }));
        assertEquals(current, banks.entries(bank.reference()));
        assertTrue(
                banks.saveAtlas(
                        bank.reference(),
                        paths,
                        Map.of(),
                        positions,
                        next,
                        uses -> Map.of(uses.getFirst().entryId(), kept.getFirst().id())));
        assertEquals(kept.size(), banks.entries(bank.reference()).size());
        assertEquals(
                kept.getFirst().index(),
                fixture.json.readTree(path.toFile()).at("/layers/0/tiles/0/glyph_id").intValue());
    }

    @Test
    void legacyVariantPublishesOnlyItsAssignedSlotAndKeepsDraftChangesLocalToTheMaterial()
            throws Exception {
        var image = source();
        var bank =
                banks.create("legacy_variants", image.id(), List.of(image.crops().getFirst().id()));
        var ref = bank.reference();
        var original = banks.palettes(ref).getFirst();
        var path = bank.root().resolve("asset.json");
        var manifest =
                (com.fasterxml.jackson.databind.node.ObjectNode)
                        fixture.json.readTree(path.toFile());
        manifest.put("schema_version", 1).remove(List.of("glyph_slots", "palette_slots"));
        ((com.fasterxml.jackson.databind.node.ObjectNode)
                        manifest.at("/output/pipeline/palettes/0"))
                .remove("palette_id");
        fixture.json.writeValue(path.toFile(), manifest);
        var assignments = bank.root().resolve("library-palettes.studio.json");
        fixture.json.writeValue(assignments.toFile(), Map.of(original.id(), 0));
        var baseline = Files.readAllBytes(path);
        String id = UUID.randomUUID().toString();
        banks.savePalette(ref, id, "Draft", original.colors(), false, original.scheme());
        assertArrayEquals(baseline, Files.readAllBytes(path));
        banks.savePalette(ref, id, "Published", original.colors(), true, original.scheme());
        var first = fixture.json.readTree(assignments.toFile()).get(id).intValue();
        assertTrue(first > 0);
        var published = Files.readAllBytes(path);
        banks.savePalette(ref, id, "Renamed", original.colors(), true, original.scheme());
        assertArrayEquals(published, Files.readAllBytes(path));
        banks.savePalette(ref, id, "Paused", original.colors(), false, original.scheme());
        assertEquals(
                1, fixture.json.readTree(path.toFile()).at("/output/pipeline/palettes").size());
        banks.savePalette(ref, id, "Back", original.colors(), true, original.scheme());
        assertEquals(
                first,
                fixture.json
                        .readTree(path.toFile())
                        .at("/output/pipeline/palettes/1/index")
                        .intValue());
        var back =
                banks.palettes(ref).stream()
                        .filter(p -> p.id().equals(id))
                        .findFirst()
                        .orElseThrow();
        banks.deletePalette(ref, back);
        assertFalse(fixture.json.readTree(assignments.toFile()).has(id));
        assertEquals(
                1, fixture.json.readTree(path.toFile()).at("/output/pipeline/palettes").size());
        assertEquals(List.of(original), banks.palettes(ref));
    }

    @Test
    void unusedLastEntryCanBeRemovedAndItsColorVariationReturnsWhenReadded() throws Exception {
        var s = source();
        var ids = List.of(s.crops().getFirst().id());
        var bank = banks.create("forest", s.id(), ids);
        var original = banks.palettes(bank.reference()).getFirst();
        String variant = UUID.randomUUID().toString();
        banks.savePalette(bank.reference(), variant, "Outono", original.colors(), false);
        assertFalse(
                banks.palettes(bank.reference()).stream()
                        .filter(p -> p.id().equals(variant))
                        .findFirst()
                        .orElseThrow()
                        .published());
        banks.reorder(bank.reference(), List.of());
        assertTrue(banks.entries(bank.reference()).isEmpty());
        banks.append(bank.reference(), s.id(), ids);
        assertTrue(banks.palettes(bank.reference()).stream().anyMatch(p -> p.id().equals(variant)));
    }

    @Test
    void reimportCanReplaceEveryColorOfAFullSixteenColorScheme() throws Exception {
        var image =
                new java.awt.image.BufferedImage(
                        16, 16, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 16; y++)
            for (int x = 0; x < 16; x++) image.setRGB(x, y, 0xff000000 | ((x % 4) * 4 + y % 4));
        var path = temp.resolve("full.png");
        javax.imageio.ImageIO.write(image, "png", path.toFile());
        var source = images.importPng(path, 16);
        var crop = new ImageLibrary.Crop(UUID.randomUUID().toString(), 0, 0);
        source = images.saveCrops(source.id(), List.of(crop));
        var bank = banks.create("full", source.id(), List.of(crop.id()));
        var id = banks.entries(bank.reference()).getFirst().id();
        for (int y = 0; y < 16; y++)
            for (int x = 0; x < 16; x++) image.setRGB(x, y, 0xff800000 | ((x % 4) * 4 + y % 4));
        javax.imageio.ImageIO.write(image, "png", images.origin(source.id()).toFile());
        banks.reimport(source.id());
        assertEquals(id, banks.entries(bank.reference()).getFirst().id());
        assertEquals(16, banks.palettes(bank.reference()).getFirst().colors().size());
    }

    @Test
    void manuallyAssignedGroupsSurviveReconciliationAndRespectLocks() throws Exception {
        var image = source();
        var ids = image.crops().stream().map(ImageLibrary.Crop::id).toList();
        var bank = banks.create("manual", image.id(), ids.subList(0, 2));
        var entries = banks.entries(bank.reference());
        var original =
                banks.palettes(bank.reference()).stream()
                        .filter(GlyphBanks.Palette::original)
                        .findFirst()
                        .orElseThrow();
        var first = entries.getFirst().id();
        var second = entries.get(1).id();
        banks.saveGroup(
                bank.reference(), original.scheme(), original.artifacts(), List.of(first), false);
        banks.saveGroup(bank.reference(), "terrain", List.of(), List.of(second), false);
        var groups = banks.palettes(bank.reference());
        assertEquals(
                List.of(second),
                groups.stream()
                        .filter(p -> p.scheme().equals("terrain"))
                        .findFirst()
                        .orElseThrow()
                        .artifacts());
        assertThrows(
                IllegalStateException.class,
                () ->
                        banks.saveGroup(
                                bank.reference(),
                                original.scheme(),
                                original.artifacts(),
                                List.of(first),
                                false));
        banks.reorder(bank.reference(), entries.stream().map(GlyphBanks.Entry::path).toList());
        assertEquals(
                List.of(second),
                banks.palettes(bank.reference()).stream()
                        .filter(p -> p.scheme().equals("terrain"))
                        .findFirst()
                        .orElseThrow()
                        .artifacts());
        banks.saveGroup(bank.reference(), "terrain", List.of(second), List.of(), true);
        banks.append(bank.reference(), image.id(), List.of(ids.get(2)));
        assertFalse(
                banks.palettes(bank.reference()).stream()
                        .filter(GlyphBanks.Palette::original)
                        .anyMatch(p -> p.artifacts().contains(second)),
                "Explicitly unassigned tiles stay unassigned");
        banks.setLocked(bank.reference(), true);
        assertThrows(
                IllegalStateException.class,
                () -> banks.saveGroup(bank.reference(), "new", List.of(), List.of(second), false));
    }

    @Test
    void manualGroupRejectsMoreThanSixteenColorsWithoutPublishing() throws Exception {
        var image =
                new java.awt.image.BufferedImage(
                        32, 16, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 16; y++)
            for (int x = 0; x < 32; x++)
                image.setRGB(x, y, 0xff000000 | (x < 16 ? 0 : 0x10000) | ((x % 4) * 4 + y % 4));
        var path = temp.resolve("too-many.png");
        javax.imageio.ImageIO.write(image, "png", path.toFile());
        var source = images.importPng(path, 16);
        var crops =
                List.of(
                        new ImageLibrary.Crop(UUID.randomUUID().toString(), 0, 0),
                        new ImageLibrary.Crop(UUID.randomUUID().toString(), 1, 0));
        source = images.saveCrops(source.id(), crops);
        var bank =
                banks.create(
                        "limit", source.id(), crops.stream().map(ImageLibrary.Crop::id).toList());
        var groups = banks.palettes(bank.reference());
        var first = groups.getFirst();
        var second = groups.get(1);
        banks.saveGroup(bank.reference(), second.scheme(), second.artifacts(), List.of(), true);
        var before = Files.readAllBytes(bank.root().resolve("glyph-material.json"));
        var both = new ArrayList<>(first.artifacts());
        both.addAll(second.artifacts());
        assertThrows(
                IllegalStateException.class,
                () ->
                        banks.saveGroup(
                                bank.reference(), first.scheme(), first.artifacts(), both, false));
        assertArrayEquals(before, Files.readAllBytes(bank.root().resolve("glyph-material.json")));
    }

    @Test
    void paletteChangesPreserveVariationWhenTilesMoveOrAreRemoved() throws Exception {
        var sharedImage = source();
        {
            var image = sharedImage;
            var bank =
                    banks.create(
                            "transfer",
                            image.id(),
                            image.crops().subList(0, 2).stream()
                                    .map(ImageLibrary.Crop::id)
                                    .toList());
            var entries = banks.entries(bank.reference());
            var group = banks.palettes(bank.reference()).getFirst();
            assertEquals(2, group.colors().size());
            var variation = List.of(0x102030FFL, 0x405060FFL);
            String variant = UUID.randomUUID().toString();
            banks.savePalette(
                    bank.reference(), variant, "Alterada", variation, false, group.scheme());
            var moved = entries.getFirst().id();
            banks.saveGroup(bank.reference(), "novo", List.of(), List.of(moved), false);
            var palettes = banks.palettes(bank.reference());
            var original =
                    palettes.stream()
                            .filter(p -> p.original() && p.scheme().equals(group.scheme()))
                            .findFirst()
                            .orElseThrow();
            assertEquals(List.of(entries.get(1).id()), original.artifacts());
            assertEquals(List.of(group.colors().get(1)), original.colors());
            assertEquals(
                    List.of(variation.get(1)),
                    palettes.stream()
                            .filter(p -> p.id().equals(variant))
                            .findFirst()
                            .orElseThrow()
                            .colors());
            assertEquals(
                    List.of(group.colors().getFirst()),
                    palettes.stream()
                            .filter(p -> p.original() && p.scheme().equals("novo"))
                            .findFirst()
                            .orElseThrow()
                            .colors());
        }
        {
            var image = sharedImage;
            var bank =
                    banks.create(
                            "remove-color",
                            image.id(),
                            image.crops().subList(0, 2).stream()
                                    .map(ImageLibrary.Crop::id)
                                    .toList());
            var entries = banks.entries(bank.reference());
            var group = banks.palettes(bank.reference()).getFirst();
            String variant = UUID.randomUUID().toString();
            var colors = List.of(0x102030FFL, 0x405060FFL);
            banks.savePalette(bank.reference(), variant, "Alterada", colors, false, group.scheme());
            banks.reorder(bank.reference(), List.of(entries.get(1).path()));
            var palettes = banks.palettes(bank.reference());
            assertEquals(
                    List.of(group.colors().get(1)),
                    palettes.stream()
                            .filter(GlyphBanks.Palette::original)
                            .findFirst()
                            .orElseThrow()
                            .colors());
            assertEquals(
                    List.of(colors.get(1)),
                    palettes.stream()
                            .filter(p -> p.id().equals(variant))
                            .findFirst()
                            .orElseThrow()
                            .colors());
        }
    }

    @Test
    void removingGroupPreservesOtherPalettesTilesAndSceneReferences() throws Exception {
        var image = source();
        var bank =
                banks.create(
                        "remove-group",
                        image.id(),
                        image.crops().subList(0, 2).stream().map(ImageLibrary.Crop::id).toList());
        var entries = banks.entries(bank.reference());
        var group = banks.palettes(bank.reference()).getFirst();
        var first = entries.getFirst().id();
        var second = entries.get(1).id();
        banks.saveGroup(bank.reference(), group.scheme(), group.artifacts(), List.of(first), false);
        banks.saveGroup(bank.reference(), "other", List.of(), List.of(second), false);
        var before = banks.palettes(bank.reference());
        var source =
                before.stream()
                        .filter(p -> p.original() && p.scheme().equals(group.scheme()))
                        .findFirst()
                        .orElseThrow();
        String variant = UUID.randomUUID().toString();
        banks.savePalette(
                bank.reference(), variant, "Alterada", source.colors(), false, source.scheme());
        before = banks.palettes(bank.reference());
        var stable = before.stream().filter(p -> p.scheme().equals(group.scheme())).toList();
        fixture.scene("map", bank.reference(), false);
        var folder = fixture.root.resolve("assets/map");
        var scene = folder.resolve("scene-bank.studio.json");
        var document = fixture.json.readTree(scene.toFile());
        var layer = (com.fasterxml.jackson.databind.node.ObjectNode) document.path("layers").get(0);
        layer.put("enabled", true);
        var cell = layer.putArray("tiles").addObject();
        cell.put("active", true);
        cell.put("glyph_id", 0);
        cell.put("palette_id", 0);
        cell.put("flip_x", false);
        cell.put("flip_y", false);
        fixture.json.writeValue(scene.toFile(), document);
        var metadata = new p.studio.core.assets.metadata.AssetStudioMetadataService(fixture.json);
        new p.studio.core.assets.scene.SceneBankWorkflowService(fixture.catalog, fixture.json)
                .writeComposition(
                        fixture.project,
                        folder,
                        metadata.read(folder, AssetFamily.SCENE_BANK).sceneBankMetadata());
        var sceneBefore = Files.readAllBytes(scene);
        var imagesBefore = new ArrayList<byte[]>();
        for (var entry : entries)
            imagesBefore.add(Files.readAllBytes(bank.root().resolve(entry.path())));
        var positions = banks.positions(bank.reference(), entries);
        banks.saveGroup(bank.reference(), "other", List.of(second), List.of(), true);
        assertEquals(
                stable,
                banks.palettes(bank.reference()).stream()
                        .filter(p -> p.scheme().equals(group.scheme()))
                        .toList());
        assertEquals(entries, banks.entries(bank.reference()));
        assertEquals(positions, banks.positions(bank.reference(), entries));
        assertArrayEquals(sceneBefore, Files.readAllBytes(scene));
        for (int i = 0; i < entries.size(); i++)
            assertArrayEquals(
                    imagesBefore.get(i),
                    Files.readAllBytes(bank.root().resolve(entries.get(i).path())));
    }

    @Test
    void deletionOfUnpublishedVariantChecksIdentityAndExpectedColors() throws Exception {
        var image = source();
        var bank = banks.create("drafts", image.id(), List.of(image.crops().getFirst().id()));
        var ref = bank.reference();
        var original = banks.palettes(ref).getFirst();
        String id = UUID.randomUUID().toString();
        banks.savePalette(ref, id, "Draft", original.colors(), false, original.scheme());
        var draft =
                banks.palettes(ref).stream()
                        .filter(p -> id.equals(p.id()))
                        .findFirst()
                        .orElseThrow();
        var colors = new ArrayList<>(draft.colors());
        colors.set(0, colors.getFirst() ^ 0xff00L);
        banks.savePalette(ref, id, "Draft", colors, false, original.scheme());
        var updated =
                banks.palettes(ref).stream()
                        .filter(p -> id.equals(p.id()))
                        .findFirst()
                        .orElseThrow();
        var manifest = bank.root().resolve("asset.json");
        var material = bank.root().resolve("glyph-material.json");
        var originalManifest = Files.readAllBytes(manifest);
        var originalMaterial = Files.readAllBytes(material);
        assertThrows(IllegalStateException.class, () -> banks.deletePalette(ref, draft));
        fixture.scene("map", ref, false);
        var path = fixture.root.resolve("assets/map/scene-bank.studio.json");
        var scene = fixture.json.readTree(path.toFile());
        var layer = (com.fasterxml.jackson.databind.node.ObjectNode) scene.at("/layers/0");
        String bankUuid = fixture.json.readTree(originalManifest).path("asset_uuid").asText();
        layer.put("enabled", true).put("glyph_bank_uuid", bankUuid);
        layer.putArray("tiles")
                .addObject()
                .put("active", true)
                .put("glyph_id", 0)
                .put("palette_ref", id);
        fixture.json.writeValue(path.toFile(), scene);
        var blocked =
                assertThrows(IllegalStateException.class, () -> banks.deletePalette(ref, updated));
        assertTrue(blocked.getMessage().contains("map"), blocked.getMessage());
        assertArrayEquals(originalMaterial, Files.readAllBytes(material));
        assertArrayEquals(originalManifest, Files.readAllBytes(manifest));
        layer.put("enabled", false);
        fixture.json.writeValue(path.toFile(), scene);
        banks.deletePalette(ref, updated);
        assertEquals(List.of(original), banks.palettes(ref));
        assertArrayEquals(originalManifest, Files.readAllBytes(manifest));
    }

    @Test
    void deletingVariantProtectsSceneUsesAndRemovesItsPublishedSlot() throws Exception {
        var image = source();
        var bank = banks.create("variants", image.id(), List.of(image.crops().getFirst().id()));
        var original = banks.palettes(bank.reference()).getFirst();
        String id = UUID.randomUUID().toString();
        var colors = new ArrayList<>(original.colors());
        colors.set(0, 0xCC7733FFL);
        banks.savePalette(bank.reference(), id, "Outono", colors, true, original.scheme());
        var variant =
                banks.palettes(bank.reference()).stream()
                        .filter(p -> p.id().equals(id))
                        .findFirst()
                        .orElseThrow();
        int slot =
                BankPalettePublication.slot(
                        fixture.json.readTree(bank.root().resolve("asset.json").toFile()), id);
        assertTrue(slot > 0);
        fixture.scene("map", bank.reference(), false);
        var folder = fixture.root.resolve("assets/map");
        var scene = folder.resolve("scene-bank.studio.json");
        var document = fixture.json.readTree(scene.toFile());
        var layer = (com.fasterxml.jackson.databind.node.ObjectNode) document.path("layers").get(0);
        layer.put("enabled", true);
        var cell = layer.putArray("tiles").addObject();
        cell.put("active", true);
        cell.put("glyph_id", 0);
        cell.put("palette_id", slot);
        cell.put("flip_x", false);
        cell.put("flip_y", false);
        fixture.json.writeValue(scene.toFile(), document);
        var metadata = new p.studio.core.assets.metadata.AssetStudioMetadataService(fixture.json);
        new p.studio.core.assets.scene.SceneBankWorkflowService(fixture.catalog, fixture.json)
                .writeComposition(
                        fixture.project,
                        folder,
                        metadata.read(folder, AssetFamily.SCENE_BANK).sceneBankMetadata());
        var before = Files.readAllBytes(bank.root().resolve("glyph-material.json"));
        assertThrows(
                IllegalStateException.class, () -> banks.deletePalette(bank.reference(), variant));
        assertArrayEquals(before, Files.readAllBytes(bank.root().resolve("glyph-material.json")));
        cell.put("palette_id", 0);
        fixture.json.writeValue(scene.toFile(), document);
        new p.studio.core.assets.scene.SceneBankWorkflowService(fixture.catalog, fixture.json)
                .writeComposition(
                        fixture.project,
                        folder,
                        metadata.read(folder, AssetFamily.SCENE_BANK).sceneBankMetadata());
        banks.setLocked(bank.reference(), true);
        assertThrows(
                IllegalStateException.class, () -> banks.deletePalette(bank.reference(), variant));
        banks.setLocked(bank.reference(), false);
        banks.deletePalette(bank.reference(), variant);
        assertFalse(banks.palettes(bank.reference()).stream().anyMatch(p -> p.id().equals(id)));
        assertEquals(original, banks.palettes(bank.reference()).getFirst());
        var manifest = fixture.json.readTree(bank.root().resolve("asset.json").toFile());
        assertFalse(
                java.util.stream.StreamSupport.stream(
                                manifest.path("output")
                                        .path("pipeline")
                                        .path("palettes")
                                        .spliterator(),
                                false)
                        .anyMatch(p -> p.path("index").asInt() == slot));
    }
}
