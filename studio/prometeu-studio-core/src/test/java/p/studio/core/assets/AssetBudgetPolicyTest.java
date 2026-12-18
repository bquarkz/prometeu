package p.studio.core.assets;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import p.packer.dtos.PackerPackPlanDTO;
import p.studio.api.assets.AssetBatches;
import p.studio.api.assets.AssetBudgets;

final class AssetBudgetPolicyTest {
    @Test
    void glyphCountIsNotPresentedAsPixelCapacity() {
        var bank =
                new PackerPackPlanDTO.Bank(
                        1,
                        "asset:id:1",
                        Path.of("assets/bank"),
                        "GLYPH",
                        true,
                        2,
                        Map.of(),
                        List.of());
        var plan = new PackerPackPlanDTO(List.of(bank), List.of(), List.of());
        var revision =
                new AssetBatches.Revision(
                        AssetBatches.CONTRACT_VERSION, "0".repeat(64), Map.of(), Set.of());
        var snapshot =
                new AssetBudgetPolicy()
                        .evaluate(
                                revision,
                                AssetBudgets.ProfileSelection.unknown(null, "No profile"),
                                plan,
                                List.of());
        var content = snapshot.content().getFirst();
        assertEquals("glyphs", content.unit());
        assertEquals(2, content.used());
        assertNull(content.limit());
    }
}
