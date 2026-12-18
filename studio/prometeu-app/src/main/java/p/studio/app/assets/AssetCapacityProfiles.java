package p.studio.app.assets;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import p.studio.api.assets.AssetBudgets.*;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.app.runtime.ProductVersion;
import p.studio.core.shipper.CompilerBuildGateway.NativeSceneTarget;

/** Limits are part of the product contract, selected by exact product version. */
public final class AssetCapacityProfiles {
    public AssetCapacityProfiles(ObjectMapper json) {}

    public ProfileSelection select(ProjectLocalStudioSetup setup) {
        if (setup == null || setup.prometeuRuntimePath() == null)
            return ProfileSelection.unknown(null, "No runtime installation selected");
        try {
            ProductVersion.requireCompatible(setup.prometeuRuntimePath());
            var profile =
                    new Profile(
                            1,
                            "product-runtime",
                            ProductVersion.studio(),
                            null,
                            Map.of(BankType.glyph, 16, BankType.sound, 16, BankType.scene, 16),
                            List.of());
            return new ProfileSelection(
                    QualificationState.declared, null, profile, "Product runtime contract");
        } catch (IllegalArgumentException | IllegalStateException incompatible) {
            return ProfileSelection.unknown(null, incompatible.getMessage());
        }
    }

    public boolean supportsNativeScene(ProjectLocalStudioSetup setup) {
        return nativeSceneTarget(setup).isPresent();
    }

    public Optional<NativeSceneTarget> nativeSceneTarget(ProjectLocalStudioSetup setup) {
        var selected = select(setup);
        return selected.profile() == null
                ? Optional.empty()
                : Optional.of(new NativeSceneTarget(selected.profile(), Map.of()));
    }
}
