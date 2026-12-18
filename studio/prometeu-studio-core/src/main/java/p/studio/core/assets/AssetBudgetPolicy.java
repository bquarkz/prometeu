package p.studio.core.assets;

import java.util.*;
import p.packer.dtos.PackerPackPlanDTO;
import p.studio.api.assets.*;
import p.studio.api.assets.AssetBudgets.*;

/** Distinct bank-content and residency views over the final packer plan. */
public final class AssetBudgetPolicy {
    public Snapshot evaluate(
            AssetBatches.Revision revision,
            ProfileSelection profile,
            PackerPackPlanDTO plan,
            List<AssetBatches.Diagnostic> producerDiagnostics) {
        var pools = new ArrayList<Pool>();
        var content = new ArrayList<Content>();
        var diagnostics = new ArrayList<>(producerDiagnostics);
        var byId = new HashMap<Integer, PackerPackPlanDTO.Bank>();
        plan.banks()
                .forEach(b -> {
                    if (b.assetId() != null) byId.put(b.assetId(), b);
                });
        for (var type : BankType.values()) {
            var banks =
                    plan.banks().stream()
                            .filter(b -> b.bankType().equals(type.runtimeTag()))
                            .toList();
            var included = banks.stream().filter(PackerPackPlanDTO.Bank::included).toList();
            var preloads = new ArrayList<Preload>();
            var preloadedIds = new HashSet<Integer>();
            for (var entry : plan.preload())
                if (entry.bankType().equals(type.runtimeTag())) {
                    var bank = byId.get(entry.assetId());
                    if (bank == null)
                        throw new IllegalArgumentException(
                                "Final preload refers to an unknown bank");
                    preloadedIds.add(entry.assetId());
                    var dependencies =
                            bank.coldDependencies().stream()
                                    .map(byId::get)
                                    .filter(Objects::nonNull)
                                    .map(b -> AssetReference.of(b.reference()))
                                    .toList();
                    preloads.add(new Preload(bank(bank), entry.slot(), dependencies));
                }
            Integer limit = profile.profile() == null ? null : profile.profile().limits().get(type);
            var pool =
                    new Pool(
                            type,
                            banks.stream().map(AssetBudgetPolicy::bank).toList(),
                            banks.stream()
                                    .filter(PackerPackPlanDTO.Bank::buildSelected)
                                    .map(AssetBudgetPolicy::bank)
                                    .toList(),
                            preloads,
                            included.stream()
                                    .filter(b -> !preloadedIds.contains(b.assetId()))
                                    .map(AssetBudgetPolicy::bank)
                                    .toList(),
                            limit);
            pools.add(pool);
            for (var b : banks) {
                if (type == BankType.sound && b.decodedBytes() != null) {
                    var bytes = b.decodedBytes();
                    long limitBytes = SoundBanks.MAX_DECODED_BYTES;
                    content.add(
                            new Content(
                                    AssetReference.of(b.reference()),
                                    type,
                                    "decoded_bytes",
                                    bytes,
                                    b.included() ? limitBytes : null));
                    if (b.included() && bytes > limitBytes) {
                        String path = b.root().toString();
                        diagnostics.add(
                                new AssetBatches.Diagnostic(
                                        "studio",
                                        "SOUND_BANK_SIZE_EXCEEDED",
                                        "ERROR",
                                        path
                                                + " uses "
                                                + bytes
                                                + " decoded bytes (limit "
                                                + limitBytes
                                                + ").",
                                        true,
                                        path,
                                        path,
                                        AssetFamily.SOUND_BANK,
                                        List.of(),
                                        List.of(),
                                        List.of(),
                                        bytes,
                                        bytes,
                                        limitBytes,
                                        Map.of()));
                    }
                    continue;
                }
                // The pack plan provides a count, not the dimensions needed for pixel capacity.
                content.add(
                        new Content(
                                AssetReference.of(b.reference()),
                                type,
                                type == BankType.glyph ? "glyphs" : "declared_artifacts",
                                b.contentCount(),
                                null));
            }
            if (pool.exceedsKnownLimit())
                diagnostics.add(
                        diagnostic(
                                "PRELOAD_CAPACITY_EXCEEDED",
                                "ERROR",
                                true,
                                "Preload exceeds the runtime " + type + " pool",
                                type,
                                pool,
                                profile));
            if (pool.potentialExceedsKnownLimit())
                diagnostics.add(
                        diagnostic(
                                "POTENTIAL_RESIDENCY_EXCEEDED",
                                "WARNING",
                                false,
                                "Potential dynamic loads exceed the pool; simultaneous residency is not established",
                                type,
                                pool,
                                profile));
            if (profile.state() != QualificationState.unknown
                    && limit == null
                    && pool.requiredSlots() > 0)
                diagnostics.add(
                        diagnostic(
                                "PRELOAD_CAPACITY_UNKNOWN",
                                "ERROR",
                                true,
                                "Preload of "
                                        + type.runtimeTag()
                                        + " requires a runtime slot limit",
                                type,
                                pool,
                                profile));
        }
        for (var bank : plan.banks())
            if (bank.included())
                for (int dependency : bank.coldDependencies()) {
                    var target = byId.get(dependency);
                    if (target == null || !target.included())
                        diagnostics.add(
                                new AssetBatches.Diagnostic(
                                        "packer",
                                        "SCENE_DEPENDENCY_NOT_IN_BUILD",
                                        "ERROR",
                                        "A scene's cold glyph dependency is absent from the pack set",
                                        true,
                                        bank.root().toString(),
                                        bank.root().toString(),
                                        AssetFamily.SCENE_BANK,
                                        List.of(),
                                        List.of(),
                                        List.of(),
                                        null,
                                        null,
                                        null,
                                        Map.of(
                                                "assetId",
                                                Objects.requireNonNullElse(bank.assetId(), 0),
                                                "dependencyAssetId",
                                                dependency)));
                }
        return new Snapshot(revision, profile, content, pools, diagnostics);
    }

    private static Bank bank(PackerPackPlanDTO.Bank bank) {
        return new Bank(AssetReference.of(bank.reference()), bank.root().toString());
    }

    private static AssetBatches.Diagnostic diagnostic(
            String code,
            String severity,
            boolean blocking,
            String message,
            BankType type,
            Pool pool,
            ProfileSelection profile) {
        var context = new LinkedHashMap<String, Object>();
        context.put("bankType", type.name());
        context.put(
                "slots",
                pool.effectivePreload().stream()
                        .map(preload ->
                                Map.of(
                                        "asset",
                                        preload.bank().asset().rawValue(),
                                        "path",
                                        preload.bank().path(),
                                        "slot",
                                        preload.slot(),
                                        "dependencies",
                                        preload.dependencies().stream()
                                                .map(AssetReference::rawValue)
                                                .toList()))
                        .toList());
        context.put(
                "potentialDynamic",
                pool.potentialDynamic().stream()
                        .map(bank -> Map.of("asset", bank.asset().rawValue(), "path", bank.path()))
                        .toList());
        if (profile.profile() != null) context.put("profileId", profile.profile().profileId());
        return new AssetBatches.Diagnostic(
                "studio",
                code,
                severity,
                message,
                blocking,
                null,
                null,
                null,
                List.of(),
                List.of(),
                List.of(),
                (long) pool.requiredSlots(),
                (long) pool.requiredSlots(),
                pool.limit() == null ? null : pool.limit().longValue(),
                context);
    }
}
