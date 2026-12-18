package p.studio.core.assets.bank;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import p.studio.api.assets.AssetCapacityLevel;
import p.studio.api.assets.AssetCapacityPolicy;
import p.studio.api.assets.AssetCapacityState;
import p.studio.api.assets.AssetConfigurationField;
import p.studio.api.assets.AssetFamily;
import p.studio.api.assets.AssetReference;
import p.studio.api.assets.metadata.AssetStudioGlyphSpecialization;
import p.studio.api.assets.workspace.*;

final class DefaultAssetBankCompositionSessionTest {
    private DefaultAssetBankCompositionSession coordinator() {
        return new DefaultAssetBankCompositionSession(new TestCapacityPolicy());
    }

    @Test
    void tileFamilyBlocksSelectionAfterSlotCapacity() {
        final DefaultAssetBankCompositionSession coordinator = coordinator();
        coordinator.replaceDetails(tileDetails("32x32", 65));
        coordinator.beginEdit();

        coordinator.moveToSelected(coordinator.state().availableFiles());

        assertEquals(64, coordinator.state().selectedFiles().size());
        assertTrue(coordinator.state().capacityState().blocked());
    }

    @Test
    void tileFamilyUsesAtlasCapacityFor8x8Tiles() {
        final DefaultAssetBankCompositionSession coordinator = coordinator();
        coordinator.replaceDetails(tileDetails("8x8", 1_100));
        coordinator.beginEdit();

        coordinator.moveToSelected(coordinator.state().availableFiles());

        assertEquals(1_024, coordinator.state().selectedFiles().size());
        assertEquals("1024 / 1024", coordinator.state().capacityState().labelText());
        assertTrue(coordinator.state().capacityState().blocked());
    }

    @Test
    void tileFamilyUsesAtlasCapacityFor16x16Tiles() {
        final DefaultAssetBankCompositionSession coordinator = coordinator();
        coordinator.replaceDetails(tileDetails("16x16", 300));
        coordinator.beginEdit();

        coordinator.moveToSelected(coordinator.state().availableFiles());

        assertEquals(256, coordinator.state().selectedFiles().size());
        assertEquals("256 / 256", coordinator.state().capacityState().labelText());
        assertTrue(coordinator.state().capacityState().blocked());
    }

    @Test
    void tileFamilyUsesAtlasCapacityFor32x32Tiles() {
        final DefaultAssetBankCompositionSession coordinator = coordinator();
        coordinator.replaceDetails(tileDetails("32x32", 100));
        coordinator.beginEdit();

        coordinator.moveToSelected(coordinator.state().availableFiles());

        assertEquals(64, coordinator.state().selectedFiles().size());
        assertEquals("64 / 64", coordinator.state().capacityState().labelText());
        assertTrue(coordinator.state().capacityState().blocked());
    }

    @Test
    void soundFamilyBlocksSelectionAfterByteCapacity() {
        final DefaultAssetBankCompositionSession coordinator = coordinator();
        coordinator.replaceDetails(soundDetails(600_000L, 600_000L));
        coordinator.beginEdit();

        coordinator.moveToSelected(coordinator.state().availableFiles());

        assertEquals(1, coordinator.state().selectedFiles().size());
        assertTrue(coordinator.state().capacityState().progress() > 0.5d);
    }

    @Test
    void resetAndCancelFollowStudioFormSessionLifecycle() {
        final DefaultAssetBankCompositionSession coordinator = coordinator();
        coordinator.replaceDetails(tileDetails("16x16", 2));
        coordinator.beginEdit();

        final var firstFile = coordinator.state().availableFiles().subList(0, 1);
        coordinator.moveToSelected(firstFile);
        assertTrue(coordinator.state().dirty());

        coordinator.reset();
        assertFalse(coordinator.state().dirty());

        coordinator.moveToSelected(firstFile);
        assertTrue(coordinator.state().dirty());
        coordinator.cancel();
        assertFalse(coordinator.state().editing());
        assertFalse(coordinator.state().dirty());
    }

    private AssetWorkspaceAssetDetails tileDetails(String tileSize, int fileCount) {
        return new AssetWorkspaceAssetDetails(
                summary(AssetFamily.GLYPH_BANK),
                List.of(),
                "GLYPH_INDEXED_V1",
                "NONE",
                List.of("NONE"),
                Map.of("NONE", List.of()),
                List.of(
                        new AssetConfigurationField(
                                "tile_size", "Tile Size", "TEXT", tileSize, true, List.of())),
                Map.of(),
                new AssetWorkspaceBankCompositionDetails(
                        files("tile", fileCount, 1024L), List.of(), 0L),
                List.of(),
                null,
                null,
                AssetWorkspaceSceneBankValidation.NOT_APPLICABLE,
                List.of());
    }

    private AssetWorkspaceAssetDetails soundDetails(long firstSize, long secondSize) {
        return new AssetWorkspaceAssetDetails(
                summary(AssetFamily.SOUND_BANK),
                List.of(),
                "SOUND_V1",
                "NONE",
                List.of("NONE"),
                Map.of("NONE", List.of()),
                List.of(),
                Map.of(
                        "samples",
                        Map.of(
                                "1", Map.of("offset", 0L, "length", firstSize),
                                "2", Map.of("offset", firstSize, "length", secondSize))),
                new AssetWorkspaceBankCompositionDetails(
                        List.of(
                                new AssetWorkspaceBankCompositionFile(
                                        "a.wav", "a.wav", firstSize, 1L, null, Map.of()),
                                new AssetWorkspaceBankCompositionFile(
                                        "b.wav", "b.wav", secondSize, 1L, null, Map.of())),
                        List.of(),
                        0L),
                List.of(),
                null,
                null,
                AssetWorkspaceSceneBankValidation.NOT_APPLICABLE,
                List.of());
    }

    private List<AssetWorkspaceBankCompositionFile> files(String prefix, int count, long size) {
        return IntStream.range(0, count)
                .mapToObj(index ->
                        new AssetWorkspaceBankCompositionFile(
                                prefix + "-" + index + ".png",
                                prefix + "-" + index + ".png",
                                size,
                                1L,
                                null,
                                Map.of()))
                .toList();
    }

    private AssetWorkspaceAssetSummary summary(AssetFamily family) {
        return new AssetWorkspaceAssetSummary(
                AssetReference.forAssetId(1),
                "bank",
                AssetWorkspaceAssetState.REGISTERED,
                AssetWorkspaceBuildParticipation.INCLUDED,
                1,
                family,
                AssetStudioGlyphSpecialization.NONE,
                Path.of("/tmp/bank"),
                false,
                false);
    }

    private static final class TestCapacityPolicy implements AssetCapacityPolicy {
        @Override
        public AssetCapacityState evaluate(
                AssetFamily family,
                int count,
                Map<String, String> metadata,
                Map<String, Object> pipeline,
                long usedBytes) {
            if (family == AssetFamily.GLYPH_BANK) {
                final int maximum = maxArtifactsForGlyphBank(metadata);
                return new AssetCapacityState(
                        (double) count / maximum,
                        AssetCapacityLevel.SAFE,
                        count >= maximum,
                        count + " / " + maximum,
                        "");
            }
            final long maximum = 1024L * 1024L;
            return new AssetCapacityState(
                    (double) usedBytes / maximum,
                    AssetCapacityLevel.SAFE,
                    usedBytes >= maximum,
                    usedBytes + " / " + maximum + " bytes",
                    "");
        }

        @Override
        public int maxArtifactsForGlyphBank(Map<String, String> metadata) {
            return switch (metadata.getOrDefault("tile_size", "16x16")) {
                case "8x8" -> 1024;
                case "32x32" -> 64;
                default -> 256;
            };
        }
    }
}
