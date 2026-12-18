package p.studio.core.assets.palette;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import p.studio.api.assets.AssetFamily;
import p.studio.api.assets.AssetReference;
import p.studio.api.assets.metadata.*;
import p.studio.api.assets.workspace.*;

final class DefaultAssetPaletteSessionTest {
    private DefaultAssetPaletteSession coordinator() {
        return new DefaultAssetPaletteSession(new TestAssetColorSchemaRules());
    }

    @Test
    void derivesOriginalPaletteFromReadySchemaWhenNoPaletteRecordExists() {
        final DefaultAssetPaletteSession coordinator = coordinator();
        coordinator.replaceDetails(
                details(
                        List.of(tile("tile-a.png", "artifact-a")),
                        new AssetStudioGlyphMaterialMetadata(
                                List.of(
                                        new AssetStudioGlyphMaterialSchema(
                                                "schema-1",
                                                AssetStudioGlyphMaterialSchemaStatus.OK,
                                                1,
                                                Map.of(1, "#FF0000", 2, "#00FF00"),
                                                List.of(
                                                        new AssetStudioGlyphMaterialArtifactBinding(
                                                                "artifact-a", "fp-a")))),
                                List.of(),
                                null),
                        List.of()));

        assertTrue(coordinator.ready());
        assertEquals(1, coordinator.state().allFiles().size());
        assertEquals(
                "schema-1 / original", coordinator.state().allFiles().getFirst().displayName());
    }

    @Test
    void initialSelectionMatchesPersistedPackerPipelinePalettePayload() {
        final DefaultAssetPaletteSession coordinator = coordinator();
        final AssetStudioGlyphMaterialPalette persisted =
                new AssetStudioGlyphMaterialPalette(
                        "palette-1", "schema-1", 1, List.of("#FF0000", "#00FF00"));
        coordinator.replaceDetails(
                details(
                        List.of(tile("tile-a.png", "artifact-a")),
                        new AssetStudioGlyphMaterialMetadata(
                                List.of(
                                        new AssetStudioGlyphMaterialSchema(
                                                "schema-1",
                                                AssetStudioGlyphMaterialSchemaStatus.OK,
                                                1,
                                                Map.of(1, "#FF0000", 2, "#00FF00"),
                                                List.of(
                                                        new AssetStudioGlyphMaterialArtifactBinding(
                                                                "artifact-a", "fp-a")))),
                                List.of(persisted),
                                null),
                        List.of(Map.of("index", 0, "rgba8888", List.of(0xFF0000FF, 0x00FF00FF)))));

        assertEquals(1, coordinator.state().selectedFiles().size());
        assertEquals(
                "palette-1",
                coordinator.state().selectedFiles().getFirst().metadata().get("paletteId"));
    }

    @Test
    void previewPaletteDefaultsToAvailablePaletteWhenBuildSelectionIsEmpty() {
        final DefaultAssetPaletteSession coordinator = coordinator();
        coordinator.replaceDetails(
                details(
                        List.of(tile("tile-a.png", "artifact-a")),
                        new AssetStudioGlyphMaterialMetadata(
                                List.of(
                                        new AssetStudioGlyphMaterialSchema(
                                                "schema-1",
                                                AssetStudioGlyphMaterialSchemaStatus.OK,
                                                1,
                                                Map.of(1, "#FF0000", 2, "#00FF00"),
                                                List.of(
                                                        new AssetStudioGlyphMaterialArtifactBinding(
                                                                "artifact-a", "fp-a")))),
                                List.of(
                                        new AssetStudioGlyphMaterialPalette(
                                                "palette-1",
                                                "schema-1",
                                                1,
                                                List.of("#112233", "#445566"))),
                                null),
                        List.of()));

        assertNotNull(coordinator.state().previewPaletteFile());
        assertTrue(
                coordinator
                        .state()
                        .availableFiles()
                        .contains(coordinator.state().previewPaletteFile()));
    }

    @Test
    void originalPaletteRemainsSyntheticEvenWhenUserPaletteHasSameColors() {
        final DefaultAssetPaletteSession coordinator = coordinator();
        coordinator.replaceDetails(
                details(
                        List.of(tile("tile-a.png", "artifact-a")),
                        new AssetStudioGlyphMaterialMetadata(
                                List.of(
                                        new AssetStudioGlyphMaterialSchema(
                                                "schema-1",
                                                AssetStudioGlyphMaterialSchemaStatus.OK,
                                                1,
                                                Map.of(1, "#FF0000", 2, "#00FF00"),
                                                List.of(
                                                        new AssetStudioGlyphMaterialArtifactBinding(
                                                                "artifact-a", "fp-a")))),
                                List.of(
                                        new AssetStudioGlyphMaterialPalette(
                                                "palette-1",
                                                "schema-1",
                                                1,
                                                List.of("#FF0000", "#00FF00"))),
                                null),
                        List.of()));

        assertEquals(2, coordinator.state().allFiles().size());
        final AssetWorkspaceBankCompositionFile original =
                coordinator.state().allFiles().stream()
                        .filter(coordinator::paletteIsOriginal)
                        .findFirst()
                        .orElseThrow();
        final AssetWorkspaceBankCompositionFile userPalette =
                coordinator.state().allFiles().stream()
                        .filter(file -> "palette-1".equals(file.metadata().get("paletteId")))
                        .findFirst()
                        .orElseThrow();

        assertEquals("schema-schema-1-original", original.metadata().get("paletteId"));
        assertFalse(coordinator.paletteIsOriginal(userPalette));
    }

    @Test
    void originalPaletteTracksSchemaMaterialColorsAfterMetadataUpdate() {
        final DefaultAssetPaletteSession coordinator = coordinator();
        coordinator.replaceDetails(
                details(
                        List.of(tile("tile-a.png", "artifact-a")),
                        new AssetStudioGlyphMaterialMetadata(
                                List.of(
                                        new AssetStudioGlyphMaterialSchema(
                                                "schema-1",
                                                AssetStudioGlyphMaterialSchemaStatus.OK,
                                                1,
                                                Map.of(1, "#FF0000", 2, "#00FF00"),
                                                List.of(
                                                        new AssetStudioGlyphMaterialArtifactBinding(
                                                                "artifact-a", "fp-a")))),
                                List.of(),
                                null),
                        List.of()));

        coordinator.replaceMaterialMetadata(
                new AssetStudioGlyphMaterialMetadata(
                        List.of(
                                new AssetStudioGlyphMaterialSchema(
                                        "schema-1",
                                        AssetStudioGlyphMaterialSchemaStatus.OK,
                                        2,
                                        Map.of(1, "#112233", 2, "#445566"),
                                        List.of(
                                                new AssetStudioGlyphMaterialArtifactBinding(
                                                        "artifact-a", "fp-a")))),
                        List.of(),
                        null));

        final AssetWorkspaceBankCompositionFile original =
                coordinator.state().allFiles().stream()
                        .filter(coordinator::paletteIsOriginal)
                        .findFirst()
                        .orElseThrow();

        @SuppressWarnings("unchecked")
        final Map<String, Object> palette =
                (Map<String, Object>) original.metadata().get("palette");
        assertEquals(List.of(0xFF112233, 0xFF445566), palette.get("originalArgb8888"));
    }

    @Test
    void duplicateDetectionUsesSameSchemaColorsAndOrder() {
        final DefaultAssetPaletteSession coordinator = coordinator();
        coordinator.replaceDetails(
                details(
                        List.of(tile("tile-a.png", "artifact-a")),
                        new AssetStudioGlyphMaterialMetadata(
                                List.of(
                                        new AssetStudioGlyphMaterialSchema(
                                                "schema-1",
                                                AssetStudioGlyphMaterialSchemaStatus.OK,
                                                1,
                                                Map.of(1, "#FF0000", 2, "#00FF00"),
                                                List.of(
                                                        new AssetStudioGlyphMaterialArtifactBinding(
                                                                "artifact-a", "fp-a")))),
                                List.of(
                                        new AssetStudioGlyphMaterialPalette(
                                                "palette-1",
                                                "schema-1",
                                                1,
                                                List.of("#FF0000", "#00FF00"))),
                                null),
                        List.of()));

        assertTrue(
                coordinator.duplicatePaletteExists(
                        null, "schema-1", List.of("#FF0000", "#00FF00")));
        assertFalse(
                coordinator.duplicatePaletteExists(
                        null, "schema-1", List.of("#00FF00", "#FF0000")));
    }

    @Test
    void paletteDisplayNameUsesExplicitNameWhenPresent() {
        final DefaultAssetPaletteSession coordinator = coordinator();
        coordinator.replaceDetails(
                details(
                        List.of(tile("tile-a.png", "artifact-a")),
                        new AssetStudioGlyphMaterialMetadata(
                                List.of(
                                        new AssetStudioGlyphMaterialSchema(
                                                "schema-1",
                                                AssetStudioGlyphMaterialSchemaStatus.OK,
                                                1,
                                                Map.of(1, "#FF0000", 2, "#00FF00"),
                                                List.of(
                                                        new AssetStudioGlyphMaterialArtifactBinding(
                                                                "artifact-a", "fp-a")))),
                                List.of(
                                        new AssetStudioGlyphMaterialPalette(
                                                "palette-1",
                                                "Forest",
                                                "schema-1",
                                                1,
                                                List.of("#FF0000", "#00FF00"))),
                                null),
                        List.of()));

        final AssetWorkspaceBankCompositionFile palette = coordinator.state().allFiles().getFirst();
        assertEquals("Forest", palette.displayName());
        assertEquals("Forest", palette.metadata().get("explicitPaletteDisplayName"));
    }

    @Test
    void paletteDisplayNameFallsBackToColorsWhenNameIsBlank() {
        final DefaultAssetPaletteSession coordinator = coordinator();
        coordinator.replaceDetails(
                details(
                        List.of(tile("tile-a.png", "artifact-a")),
                        new AssetStudioGlyphMaterialMetadata(
                                List.of(
                                        new AssetStudioGlyphMaterialSchema(
                                                "schema-1",
                                                AssetStudioGlyphMaterialSchemaStatus.OK,
                                                1,
                                                Map.of(1, "#FF0000", 2, "#00FF00"),
                                                List.of(
                                                        new AssetStudioGlyphMaterialArtifactBinding(
                                                                "artifact-a", "fp-a")))),
                                List.of(
                                        new AssetStudioGlyphMaterialPalette(
                                                "palette-1",
                                                "schema-1",
                                                1,
                                                List.of("#FF0000", "#00FF00"))),
                                null),
                        List.of()));

        final AssetWorkspaceBankCompositionFile palette = coordinator.state().allFiles().getFirst();
        assertEquals("ember bloom", palette.displayName());
        assertFalse(palette.metadata().containsKey("explicitPaletteDisplayName"));
    }

    @Test
    void generatedPaletteDisplayNameUsesPoeticColorWords() {
        assertEquals("snow white", coordinator().generatedDisplayName(List.of("#FFFFFF")));
        assertEquals(
                "fog twist", coordinator().generatedDisplayName(List.of("#F2F4F4", "#707878")));
    }

    @Test
    void upsertPalettePersistsGeneratedDisplayNameWhenNameIsBlank() {
        final DefaultAssetPaletteSession coordinator = coordinator();
        coordinator.replaceDetails(
                details(
                        List.of(tile("tile-a.png", "artifact-a")),
                        new AssetStudioGlyphMaterialMetadata(
                                List.of(
                                        new AssetStudioGlyphMaterialSchema(
                                                "schema-1",
                                                AssetStudioGlyphMaterialSchemaStatus.OK,
                                                1,
                                                Map.of(1, "#F2F4F4", 2, "#707878"),
                                                List.of(
                                                        new AssetStudioGlyphMaterialArtifactBinding(
                                                                "artifact-a", "fp-a")))),
                                List.of(),
                                null),
                        List.of()));

        final AssetStudioGlyphMaterialMetadata metadata =
                coordinator.upsertPalette(
                        "palette-1", " ", "schema-1", List.of("#F2F4F4", "#707878"));

        assertEquals("fog twist", metadata.palettes().getFirst().displayName());
    }

    @Test
    void removePaletteDeletesUserPaletteEvenWhenSelectedForBuild() {
        final DefaultAssetPaletteSession coordinator = coordinator();
        coordinator.replaceDetails(
                details(
                        List.of(tile("tile-a.png", "artifact-a")),
                        new AssetStudioGlyphMaterialMetadata(
                                List.of(
                                        new AssetStudioGlyphMaterialSchema(
                                                "schema-1",
                                                AssetStudioGlyphMaterialSchemaStatus.OK,
                                                1,
                                                Map.of(1, "#FF0000", 2, "#00FF00"),
                                                List.of(
                                                        new AssetStudioGlyphMaterialArtifactBinding(
                                                                "artifact-a", "fp-a")))),
                                List.of(
                                        new AssetStudioGlyphMaterialPalette(
                                                "palette-1",
                                                "schema-1",
                                                1,
                                                List.of("#112233", "#445566"))),
                                null),
                        List.of(
                                Map.of(
                                        "originalArgb8888", List.of(0xFF112233, 0xFF445566),
                                        "rgba8888", List.of(0x112233FF, 0x445566FF)))));

        final AssetStudioGlyphMaterialMetadata metadata = coordinator.removePalette("palette-1");

        assertTrue(metadata.palettes().isEmpty());
    }

    @Test
    void removePaletteRejectsSyntheticOriginalPalette() {
        final DefaultAssetPaletteSession coordinator = coordinator();
        coordinator.replaceDetails(
                details(
                        List.of(tile("tile-a.png", "artifact-a")),
                        new AssetStudioGlyphMaterialMetadata(
                                List.of(
                                        new AssetStudioGlyphMaterialSchema(
                                                "schema-1",
                                                AssetStudioGlyphMaterialSchemaStatus.OK,
                                                1,
                                                Map.of(1, "#FF0000", 2, "#00FF00"),
                                                List.of(
                                                        new AssetStudioGlyphMaterialArtifactBinding(
                                                                "artifact-a", "fp-a")))),
                                List.of(),
                                null),
                        List.of()));

        assertThrows(
                IllegalStateException.class,
                () -> coordinator.removePalette("schema-schema-1-original"));
    }

    @Test
    void stalePaletteIsProjectedAsInvalid() {
        final DefaultAssetPaletteSession coordinator = coordinator();
        coordinator.replaceDetails(
                details(
                        List.of(tile("tile-a.png", "artifact-a")),
                        new AssetStudioGlyphMaterialMetadata(
                                List.of(
                                        new AssetStudioGlyphMaterialSchema(
                                                "schema-1",
                                                AssetStudioGlyphMaterialSchemaStatus.OK,
                                                2,
                                                Map.of(1, "#FF0000"),
                                                List.of(
                                                        new AssetStudioGlyphMaterialArtifactBinding(
                                                                "artifact-a", "fp-a")))),
                                List.of(
                                        new AssetStudioGlyphMaterialPalette(
                                                "palette-1", "schema-1", 1, List.of("#FF0000"))),
                                null),
                        List.of()));

        final AssetWorkspaceBankCompositionFile palette = coordinator.state().allFiles().getFirst();
        assertEquals(Boolean.FALSE, palette.metadata().get("valid"));
        assertTrue(((String) palette.metadata().get("invalidReason")).contains("stale"));
    }

    @Test
    void paletteIsInvalidWhenSchemaArtifactFingerprintDrifts() {
        final DefaultAssetPaletteSession coordinator = coordinator();
        coordinator.replaceDetails(
                details(
                        List.of(tile("tile-a.png", "artifact-a")),
                        new AssetStudioGlyphMaterialMetadata(
                                List.of(
                                        new AssetStudioGlyphMaterialSchema(
                                                "schema-1",
                                                AssetStudioGlyphMaterialSchemaStatus.OK,
                                                1,
                                                Map.of(1, "#FF0000"),
                                                List.of(
                                                        new AssetStudioGlyphMaterialArtifactBinding(
                                                                "artifact-a", "fp-old")))),
                                List.of(
                                        new AssetStudioGlyphMaterialPalette(
                                                "palette-1", "schema-1", 1, List.of("#FF0000"))),
                                null),
                        List.of()));

        final AssetWorkspaceBankCompositionFile palette = coordinator.state().allFiles().getFirst();
        assertEquals(Boolean.FALSE, palette.metadata().get("valid"));
        assertTrue(((String) palette.metadata().get("invalidReason")).contains("inconsistent"));
    }

    @Test
    void previewTilesAreScopedToSelectedPaletteSchema() {
        final DefaultAssetPaletteSession coordinator = coordinator();
        coordinator.replaceDetails(
                details(
                        List.of(tile("tile-a.png", "artifact-a"), tile("tile-b.png", "artifact-b")),
                        new AssetStudioGlyphMaterialMetadata(
                                List.of(
                                        new AssetStudioGlyphMaterialSchema(
                                                "schema-1",
                                                AssetStudioGlyphMaterialSchemaStatus.OK,
                                                1,
                                                Map.of(1, "#FF0000", 2, "#00FF00"),
                                                List.of(
                                                        new AssetStudioGlyphMaterialArtifactBinding(
                                                                "artifact-a", "fp-a"))),
                                        new AssetStudioGlyphMaterialSchema(
                                                "schema-2",
                                                AssetStudioGlyphMaterialSchemaStatus.OK,
                                                1,
                                                Map.of(1, "#0000FF"),
                                                List.of(
                                                        new AssetStudioGlyphMaterialArtifactBinding(
                                                                "artifact-b", "fp-b")))),
                                List.of(),
                                null),
                        List.of()));

        final AssetWorkspaceBankCompositionFile schema2Palette =
                coordinator.state().allFiles().stream()
                        .filter(file -> "schema-2".equals(file.metadata().get("schemaId")))
                        .findFirst()
                        .orElseThrow();
        coordinator.selectPreviewPalette(schema2Palette);

        assertEquals(
                List.of("tile-b.png"),
                coordinator.state().previewTileFiles().stream()
                        .map(AssetWorkspaceBankCompositionFile::path)
                        .toList());
        assertEquals(
                "schema-2", coordinator.state().previewPaletteFile().metadata().get("schemaId"));
        assertEquals(
                Map.of(1, "#0000FF"),
                coordinator.state().previewPaletteFile().metadata().get("schemaMaterialIndices"));
    }

    private AssetWorkspaceAssetDetails details(
            List<AssetWorkspaceBankCompositionFile> selectedFiles,
            AssetStudioGlyphMaterialMetadata metadata,
            List<Map<String, Object>> pipelinePalettes) {
        return new AssetWorkspaceAssetDetails(
                new AssetWorkspaceAssetSummary(
                        AssetReference.forAssetId(1),
                        "bank",
                        AssetWorkspaceAssetState.REGISTERED,
                        AssetWorkspaceBuildParticipation.INCLUDED,
                        1,
                        AssetFamily.GLYPH_BANK,
                        AssetStudioGlyphSpecialization.SPRITES,
                        Path.of("/tmp/bank"),
                        false,
                        false),
                List.of(),
                "GLYPH_INDEXED_V1",
                "NONE",
                List.of("NONE"),
                Map.of("NONE", List.of()),
                List.of(),
                Map.of(),
                new AssetWorkspaceBankCompositionDetails(List.of(), selectedFiles, 0L),
                pipelinePalettes,
                metadata,
                null,
                AssetWorkspaceSceneBankValidation.NOT_APPLICABLE,
                List.of());
    }

    private AssetWorkspaceBankCompositionFile tile(String path, String artifactId) {
        return new AssetWorkspaceBankCompositionFile(
                path,
                path,
                256L,
                1L,
                "artifact-a".equals(artifactId) ? "fp-a" : "fp-b",
                Map.of(
                        "artifactId", artifactId,
                        "tile",
                                Map.of(
                                        "width", 2,
                                        "height", 2,
                                        "paletteIndices", List.of(0, 1, 2, 0)),
                        "palette",
                                Map.of(
                                        "originalArgb8888", List.of(0xFFFF0000, 0xFF00FF00),
                                        "rgba8888", List.of(0xFF0000FF, 0x00FF00FF))));
    }
}
