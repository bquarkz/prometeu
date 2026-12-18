package p.studio.api.assets;

import java.util.*;
import java.util.stream.Collectors;

/** Bank content and global residency are independent views over the same verified inputs. */
public final class AssetBudgets {
    private AssetBudgets() {}

    public static final int CONTRACT_VERSION = 1;

    public enum BankType {
        glyph,
        sound,
        scene;

        /**
         * Studio keeps the scene category; packing publishes its tilemaps as a native TILEMAP bank.
         */
        public String runtimeTag() {
            return switch (this) {
                case glyph -> "GLYPH";
                case sound -> "SOUNDS";
                case scene -> "TILEMAP";
            };
        }
    }

    public enum QualificationState {
        known,
        declared,
        unknown
    }

    public record BoundaryEvidence(
            BankType bankType,
            int acceptedPreloads,
            int rejectedPreloads,
            String evidencePath,
            String evidenceSha256) {
        public BoundaryEvidence {
            Objects.requireNonNull(bankType);
            text(evidencePath);
            hash(evidenceSha256);
            if (acceptedPreloads < 1 || (long) rejectedPreloads != (long) acceptedPreloads + 1)
                throw new IllegalArgumentException(
                        "Qualification must cover the accepted limit and next rejected count");
        }
    }

    /** A recorded qualification or an explicitly declared product contract. */
    public record Profile(
            int contractVersion,
            String profileId,
            String runtimeVersion,
            String executableSha256,
            Map<BankType, Integer> limits,
            List<BoundaryEvidence> evidence) {
        public Profile {
            if (contractVersion != CONTRACT_VERSION)
                throw new IllegalArgumentException("Unsupported capacity profile contract");
            text(profileId);
            text(runtimeVersion);
            if (executableSha256 != null) hash(executableSha256);
            limits = Map.copyOf(limits);
            evidence = List.copyOf(evidence);
            if (limits.isEmpty() || limits.values().stream().anyMatch(limit -> limit < 1))
                throw new IllegalArgumentException(
                        "Profile requires positive limits for its bank types");
            var covered = new EnumMap<BankType, Integer>(BankType.class);
            for (var boundary : evidence) {
                if (covered.put(boundary.bankType(), boundary.acceptedPreloads()) != null)
                    throw new IllegalArgumentException("Duplicate bank qualification");
            }
            if (!evidence.isEmpty() && !covered.equals(limits))
                throw new IllegalArgumentException(
                        "Every limit requires matching boundary evidence");
        }
    }

    public record ProfileSelection(
            QualificationState state,
            String selectedExecutableSha256,
            Profile profile,
            String reason) {
        public ProfileSelection {
            Objects.requireNonNull(state);
            Objects.requireNonNull(reason);
            if (selectedExecutableSha256 != null) hash(selectedExecutableSha256);
            if (state == QualificationState.known
                    && (profile == null
                            || profile.executableSha256() == null
                            || !profile.executableSha256().equals(selectedExecutableSha256)))
                throw new IllegalArgumentException(
                        "Known profile requires the exact selected executable");
            if (state == QualificationState.declared
                    && (profile == null
                            || selectedExecutableSha256 != null
                            || profile.executableSha256() != null
                            || !profile.evidence().isEmpty()))
                throw new IllegalArgumentException(
                        "Declared product contract cannot claim qualification evidence");
            if (state == QualificationState.unknown && profile != null)
                throw new IllegalArgumentException(
                        "Unknown qualification cannot expose a selected profile");
        }

        public static ProfileSelection unknown(String selectedExecutableSha256, String reason) {
            text(reason);
            return new ProfileSelection(
                    QualificationState.unknown, selectedExecutableSha256, null, reason);
        }
    }

    public record Bank(AssetReference asset, String path) {
        public Bank {
            Objects.requireNonNull(asset);
            text(path);
        }
    }

    /** Slot comes from the final packer preload list, independently of AssetId. */
    public record Preload(Bank bank, int slot, List<AssetReference> dependencies) {
        public Preload {
            Objects.requireNonNull(bank);
            dependencies = List.copyOf(dependencies);
            if (slot < 0 || new HashSet<>(dependencies).size() != dependencies.size())
                throw new IllegalArgumentException("Invalid preload slot/dependencies");
        }
    }

    public record Content(
            AssetReference asset, BankType bankType, String unit, long used, Long limit) {
        public Content {
            Objects.requireNonNull(asset);
            Objects.requireNonNull(bankType);
            text(unit);
            if (used < 0 || limit != null && limit < 0)
                throw new IllegalArgumentException("Negative content capacity");
        }
    }

    public record Pool(
            BankType bankType,
            List<Bank> existing,
            List<Bank> buildIncluded,
            List<Preload> effectivePreload,
            List<Bank> potentialDynamic,
            Integer limit) {
        public Pool {
            Objects.requireNonNull(bankType);
            existing = List.copyOf(existing);
            buildIncluded = List.copyOf(buildIncluded);
            effectivePreload = List.copyOf(effectivePreload);
            potentialDynamic = List.copyOf(potentialDynamic);
            unique(existing);
            unique(buildIncluded);
            unique(potentialDynamic);
            unique(effectivePreload.stream().map(Preload::bank).toList());
            if (limit != null && limit < 1
                    || effectivePreload.stream().map(Preload::slot).distinct().count()
                            != effectivePreload.size())
                throw new IllegalArgumentException(
                        "Invalid global capacity or duplicate preload slot");
        }

        public int requiredSlots() {
            return effectivePreload.size();
        }

        public boolean exceedsKnownLimit() {
            return limit != null && requiredSlots() > limit;
        }

        /** A warning about potential loads, never proof of simultaneous residency. */
        public boolean potentialExceedsKnownLimit() {
            if (limit == null) return false;
            var assets = new HashSet<AssetReference>();
            effectivePreload.forEach(preload -> assets.add(preload.bank().asset()));
            potentialDynamic.forEach(bank -> assets.add(bank.asset()));
            return assets.size() > limit;
        }
    }

    public record Snapshot(
            AssetBatches.Revision revision,
            ProfileSelection qualification,
            List<Content> content,
            List<Pool> pools,
            List<AssetBatches.Diagnostic> diagnostics) {
        public Snapshot {
            Objects.requireNonNull(revision);
            Objects.requireNonNull(qualification);
            content = List.copyOf(content);
            pools = List.copyOf(pools);
            diagnostics = List.copyOf(diagnostics);
            if (pools.stream().map(Pool::bankType).distinct().count() != pools.size())
                throw new IllegalArgumentException("Duplicate global pool");
            for (var pool : pools) {
                Integer qualifiedLimit =
                        qualification.profile() == null
                                ? null
                                : qualification.profile().limits().get(pool.bankType());
                if (!Objects.equals(qualifiedLimit, pool.limit()))
                    throw new IllegalArgumentException(
                            "Pool limit must come from the selected runtime contract");
            }
            if (qualification.state() != QualificationState.unknown
                    && !pools.stream()
                            .map(Pool::bankType)
                            .collect(Collectors.toSet())
                            .containsAll(qualification.profile().limits().keySet()))
                throw new IllegalArgumentException(
                        "A selected runtime contract requires every pool");
        }

        public boolean buildAllowed() {
            return diagnostics.stream().noneMatch(AssetBatches.Diagnostic::blocking)
                    && content.stream()
                            .noneMatch(item -> item.limit() != null && item.used() > item.limit())
                    && pools.stream().noneMatch(Pool::exceedsKnownLimit);
        }

        public boolean managedExecutionAllowed() {
            return qualification.state() != QualificationState.unknown
                    && buildAllowed()
                    && pools.stream()
                            .allMatch(pool -> pool.requiredSlots() == 0 || pool.limit() != null);
        }
    }

    private static void unique(List<Bank> values) {
        if (values.stream().map(Bank::asset).distinct().count() != values.size())
            throw new IllegalArgumentException(
                    "A bank cannot consume multiple slots in the same view");
    }

    private static void text(String value) {
        if (value == null || value.isBlank())
            throw new IllegalArgumentException("Expected nonblank value");
    }

    private static void hash(String value) {
        if (value == null || !value.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("Expected SHA-256");
    }
}
