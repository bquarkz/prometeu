package p.studio.api.assets;

import java.nio.file.Path;
import java.util.Objects;

public record AssetSummary(
        AssetReference reference,
        String name,
        AssetRegistrationState registrationState,
        AssetBuildParticipation buildParticipation,
        Integer assetId,
        AssetFamily family,
        Path root,
        boolean preload,
        boolean hasDiagnostics,
        String assetUuid) {

    public AssetSummary(
            AssetReference reference,
            String name,
            AssetRegistrationState registrationState,
            AssetBuildParticipation buildParticipation,
            Integer assetId,
            AssetFamily family,
            Path root,
            boolean preload,
            boolean hasDiagnostics) {
        this(
                reference,
                name,
                registrationState,
                buildParticipation,
                assetId,
                family,
                root,
                preload,
                hasDiagnostics,
                null);
    }

    public boolean matches(AssetReference target, Path assetsRoot) {
        return reference.equals(target)
                || target.isAssetUuidReference() && target.rawValue().equals(assetUuid)
                || target.isAssetRootReference()
                        && assetsRoot.resolve(target.rawValue()).normalize().equals(root);
    }

    public AssetSummary {
        Objects.requireNonNull(reference, "reference");
        name = Objects.requireNonNull(name, "name").trim();
        Objects.requireNonNull(registrationState, "registrationState");
        Objects.requireNonNull(buildParticipation, "buildParticipation");
        family = Objects.requireNonNullElse(family, AssetFamily.UNKNOWN);
        root = Objects.requireNonNull(root, "root").toAbsolutePath().normalize();
        if (name.isBlank()) {
            throw new IllegalArgumentException("name must not be blank");
        }
    }
}
