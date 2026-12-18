package p.packer.dtos;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** Preload entries come from the very same emitter used to build assets.pa. */
public record PackerPackPlanDTO(
        List<Bank> banks, List<Preload> preload, List<PackerDiagnosticDTO> diagnostics) {
    public PackerPackPlanDTO {
        banks = List.copyOf(banks);
        preload = List.copyOf(preload);
        diagnostics = List.copyOf(diagnostics);
    }

    public record Bank(
            Integer assetId,
            String reference,
            Path root,
            String bankType,
            boolean buildSelected,
            boolean included,
            long contentCount,
            Map<String, String> metadata,
            List<Integer> coldDependencies,
            Long decodedBytes) {
        public Bank(
                Integer assetId,
                String reference,
                Path root,
                String bankType,
                boolean buildSelected,
                boolean included,
                long contentCount,
                Map<String, String> metadata,
                List<Integer> coldDependencies) {
            this(
                    assetId,
                    reference,
                    root,
                    bankType,
                    buildSelected,
                    included,
                    contentCount,
                    metadata,
                    coldDependencies,
                    null);
        }

        public Bank(
                Integer assetId,
                String reference,
                Path root,
                String bankType,
                boolean included,
                long contentCount,
                Map<String, String> metadata,
                List<Integer> coldDependencies) {
            this(
                    assetId,
                    reference,
                    root,
                    bankType,
                    included,
                    included,
                    contentCount,
                    metadata,
                    coldDependencies);
        }

        public Bank {
            metadata = Map.copyOf(metadata);
            coldDependencies = List.copyOf(coldDependencies);
        }
    }

    public record Preload(int assetId, int slot, String bankType) {}
}
