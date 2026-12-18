package p.studio.compiler.messages;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import p.animation.AnimationSource;
import p.studio.api.project.ScenePlayComposition;
import p.studio.utilities.structures.ReadOnlyList;

public record FESurfaceContext(
        ReadOnlyList<Addressable> assets,
        ReadOnlyList<AnimationSource> animations,
        Map<String, List<AssetTarget>> targetsByUuid,
        ScenePlayComposition scenePlay,
        ArenaBankDependencies bankDependencies,
        boolean experimentalNativeScene) {

    public record BankLoad(int assetId, int slot, String family) {}

    @FunctionalInterface
    public interface ArenaBankDependencies {
        List<AssetTarget> dependencies(String arena, List<BankLoad> authored);

        default List<BankLoad> preloaded() {
            return List.of();
        }
    }

    public FESurfaceContext(
            ReadOnlyList<Addressable> assets,
            ReadOnlyList<AnimationSource> animations,
            Map<String, List<AssetTarget>> targetsByUuid,
            ScenePlayComposition scenePlay,
            ArenaBankDependencies bankDependencies) {
        this(assets, animations, targetsByUuid, scenePlay, bankDependencies, false);
    }

    /** Explicit build-session opt-in; callers must pair it with a compatible runtime. */
    public FESurfaceContext withExperimentalNativeScene() {
        return new FESurfaceContext(
                assets, animations, targetsByUuid, scenePlay, bankDependencies, true);
    }

    public FESurfaceContext(
            ReadOnlyList<Addressable> assets,
            ReadOnlyList<AnimationSource> animations,
            Map<String, List<AssetTarget>> targetsByUuid,
            ScenePlayComposition scenePlay) {
        this(assets, animations, targetsByUuid, scenePlay, (arena, banks) -> List.of());
    }

    public FESurfaceContext(
            ReadOnlyList<Addressable> assets,
            ReadOnlyList<AnimationSource> animations,
            Map<String, List<AssetTarget>> targetsByUuid) {
        this(assets, animations, targetsByUuid, null);
    }

    public record AssetTarget(
            int assetId, boolean included, String romModel, String address, String bankFamily) {
        public AssetTarget(int assetId, boolean included, String romModel) {
            this(assetId, included, romModel, null, null);
        }
    }

    /**
     * Resolves an authored tilemap against the same registry snapshot supplied to every frontend.
     */
    public AssetTarget resolveTilemap(UUID uuid) {
        var entries = targetsByUuid.getOrDefault(uuid.toString(), List.of());
        if (entries.isEmpty()) throw new IllegalArgumentException("Unknown tilemap " + uuid);
        if (entries.size() != 1)
            throw new IllegalArgumentException("Ambiguous tilemap UUID " + uuid);
        var target = entries.getFirst();
        if (!target.included())
            throw new IllegalArgumentException(
                    "Tilemap " + target.address() + " (" + uuid + ") is excluded from the build");
        if (!"scene_bank".equalsIgnoreCase(target.bankFamily())) {
            throw new IllegalArgumentException(
                    "Expected a tilemap at " + target.address() + " (" + uuid + ")");
        }
        return target;
    }

    public FESurfaceContext(
            ReadOnlyList<Addressable> assets, ReadOnlyList<AnimationSource> animations) {
        this(assets, animations, Map.of());
    }

    public FESurfaceContext(ReadOnlyList<Addressable> assets) {
        this(assets, ReadOnlyList.empty());
    }

    public FESurfaceContext {
        var index = new LinkedHashMap<String, List<AssetTarget>>();
        targetsByUuid.forEach((uuid, entries) -> index.put(uuid, List.copyOf(entries)));
        targetsByUuid = Map.copyOf(index);
        assets = normalizeAssets(assets);
        animations = animations == null ? ReadOnlyList.empty() : animations;
    }

    public static FESurfaceContext empty() {
        return new FESurfaceContext(ReadOnlyList.empty());
    }

    private static ReadOnlyList<Addressable> normalizeAssets(
            final ReadOnlyList<Addressable> assets) {
        if (assets == null || assets.isEmpty()) {
            return ReadOnlyList.empty();
        }
        final var dedup = new LinkedHashMap<String, Addressable>();
        for (final var asset : assets) {
            if (asset == null || asset.address().isBlank()) {
                continue;
            }
            dedup.put(asset.address(), asset);
        }
        return ReadOnlyList.wrap(new ArrayList<>(dedup.values()));
    }
}
