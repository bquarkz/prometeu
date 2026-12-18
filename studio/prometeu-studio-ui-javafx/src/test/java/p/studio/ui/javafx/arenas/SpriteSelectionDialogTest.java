package p.studio.ui.javafx.arenas;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import p.studio.api.assets.AssetReference;
import p.studio.api.assets.GlyphBanks;
import p.studio.api.assets.metadata.AssetStudioGlyphSpecialization;
import p.studio.api.project.GameObjectDocument.BankOption;

class SpriteSelectionDialogTest {
    @Test
    void offersOnlyPublishedBanksWithSpriteSpecialization() {
        var spriteId = UUID.fromString("00000000-0000-0000-0000-000000000001");
        var tileId = UUID.fromString("00000000-0000-0000-0000-000000000002");
        var uiId = UUID.fromString("00000000-0000-0000-0000-000000000003");
        var noneId = UUID.fromString("00000000-0000-0000-0000-000000000004");
        var missingId = UUID.fromString("00000000-0000-0000-0000-000000000005");
        var sprite = option(spriteId, "assets.glyph.nested.sprite");
        var options =
                List.of(
                        sprite,
                        option(tileId, "assets.glyph.tiles"),
                        option(uiId, "assets.glyph.ui"),
                        option(noneId, "assets.glyph.none"),
                        option(missingId, "assets.glyph.missing"));
        var banks =
                List.of(
                        bank(
                                AssetReference.forAssetId(31),
                                "nested/sprite",
                                AssetStudioGlyphSpecialization.SPRITES),
                        bank(
                                AssetReference.forAssetUuid(tileId.toString()),
                                "tiles",
                                AssetStudioGlyphSpecialization.TILESET),
                        bank(
                                AssetReference.forAssetUuid(uiId.toString()),
                                "ui",
                                AssetStudioGlyphSpecialization.UI),
                        bank(
                                AssetReference.forAssetUuid(noneId.toString()),
                                "none",
                                AssetStudioGlyphSpecialization.NONE));

        assertEquals(List.of(sprite), SpriteSelectionDialog.eligibleOptions(options, banks));
        assertEquals(List.of(), SpriteSelectionDialog.eligibleOptions(options, List.of()));
    }

    private static BankOption option(UUID id, String address) {
        return new BankOption(id, address, "glyph_bank", List.of());
    }

    private static GlyphBanks.Bank bank(
            AssetReference reference, String root, AssetStudioGlyphSpecialization specialization) {
        return new GlyphBanks.Bank(
                reference,
                root,
                Path.of("/project/assets").resolve(root),
                32,
                1,
                100,
                true,
                false,
                specialization,
                true);
    }
}
