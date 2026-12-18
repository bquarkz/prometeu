package p.studio.core.assets.bank;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import p.studio.api.assets.AssetCapacityPolicy;
import p.studio.api.assets.AssetCapacityState;
import p.studio.api.assets.AssetFamily;
import p.studio.api.assets.bank.AssetBankCompositionSession;
import p.studio.api.assets.bank.AssetBankCompositionState;
import p.studio.api.assets.workspace.AssetWorkspaceAssetDetails;
import p.studio.api.assets.workspace.AssetWorkspaceBankCompositionFile;

public final class DefaultAssetBankCompositionSession implements AssetBankCompositionSession {
    private static final long MAX_SOUND_BANK_BYTES = 1024L * 1024L;

    private final AssetCapacityPolicy capacityPolicy;
    private CompositionRules rules;
    private Draft source;
    private Draft draft;
    private boolean editing;

    public DefaultAssetBankCompositionSession(AssetCapacityPolicy capacityPolicy) {
        this.capacityPolicy = Objects.requireNonNull(capacityPolicy, "capacityPolicy");
    }

    @Override
    public void replaceDetails(AssetWorkspaceAssetDetails details) {
        if (details == null) {
            rules = null;
            source = null;
            draft = null;
            editing = false;
            return;
        }
        rules = rulesFor(details);
        final Draft replacement = createDraft(details);
        if (!Objects.equals(source, replacement)) {
            source = replacement;
            draft = replacement;
            editing = false;
        }
    }

    @Override
    public boolean ready() {
        return rules != null && source != null && draft != null;
    }

    @Override
    public void beginEdit() {
        if (ready()) {
            editing = true;
        }
    }

    @Override
    public void apply() {
        if (ready()) {
            source = draft;
            editing = false;
        }
    }

    @Override
    public void reset() {
        if (ready()) {
            draft = source;
        }
    }

    @Override
    public void cancel() {
        if (ready()) {
            draft = source;
            editing = false;
        }
    }

    @Override
    public void moveToSelected(List<AssetWorkspaceBankCompositionFile> files) {
        if (!ready() || !editing) {
            return;
        }
        final List<AssetWorkspaceBankCompositionFile> requested = List.copyOf(files);
        final var requestedSet = new LinkedHashSet<>(requested);
        final List<AssetWorkspaceBankCompositionFile> accepted = new ArrayList<>();
        for (AssetWorkspaceBankCompositionFile file : draft.availableFiles()) {
            if (requestedSet.contains(file) && rules.canAdd(draft, accepted, file)) {
                accepted.add(file);
            }
        }
        draft = draft.removeFromAvailable(accepted).appendToSelected(accepted);
    }

    @Override
    public void moveToAvailable(List<AssetWorkspaceBankCompositionFile> files) {
        if (!ready() || !editing) {
            return;
        }
        final List<AssetWorkspaceBankCompositionFile> returned = new ArrayList<>(files);
        returned.sort(
                java.util.Comparator.comparing(
                        AssetWorkspaceBankCompositionFile::path, String.CASE_INSENSITIVE_ORDER));
        draft = draft.removeFromSelected(files).appendToAvailable(returned);
    }

    @Override
    public void moveUp(int selectedIndex) {
        if (!ready()
                || !editing
                || selectedIndex <= 0
                || selectedIndex >= draft.selectedFiles().size()) {
            return;
        }
        final List<AssetWorkspaceBankCompositionFile> reordered =
                new ArrayList<>(draft.selectedFiles());
        final AssetWorkspaceBankCompositionFile moved = reordered.remove(selectedIndex);
        reordered.add(selectedIndex - 1, moved);
        draft = new Draft(draft.availableFiles(), reordered);
    }

    @Override
    public void moveDown(int selectedIndex) {
        if (!ready()
                || !editing
                || selectedIndex < 0
                || selectedIndex >= draft.selectedFiles().size() - 1) {
            return;
        }
        final List<AssetWorkspaceBankCompositionFile> reordered =
                new ArrayList<>(draft.selectedFiles());
        final AssetWorkspaceBankCompositionFile moved = reordered.remove(selectedIndex);
        reordered.add(selectedIndex + 1, moved);
        draft = new Draft(draft.availableFiles(), reordered);
    }

    @Override
    public AssetBankCompositionState state() {
        if (!ready()) {
            return new AssetBankCompositionState(
                    false, false, List.of(), List.of(), emptyCapacity());
        }
        return new AssetBankCompositionState(
                editing,
                !Objects.equals(source, draft),
                draft.availableFiles(),
                draft.selectedFiles(),
                rules.evaluate(draft));
    }

    private Draft createDraft(AssetWorkspaceAssetDetails details) {
        final List<AssetWorkspaceBankCompositionFile> selected =
                details.bankComposition().selectedFiles();
        final var selectedPaths =
                selected.stream()
                        .map(AssetWorkspaceBankCompositionFile::path)
                        .collect(java.util.stream.Collectors.toSet());
        final List<AssetWorkspaceBankCompositionFile> available =
                details.bankComposition().availableFiles().stream()
                        .filter(file -> !selectedPaths.contains(file.path()))
                        .toList();
        return new Draft(available, selected);
    }

    private CompositionRules rulesFor(AssetWorkspaceAssetDetails details) {
        if (details.summary().assetFamily() == AssetFamily.GLYPH_BANK) {
            final String tileSize =
                    details.metadataFields().stream()
                            .filter(field -> field.key().equals("tile_size"))
                            .map(field -> field.value())
                            .findFirst()
                            .orElse("16x16");
            final Map<String, String> metadata = Map.of("tile_size", tileSize);
            final int maximum = capacityPolicy.maxArtifactsForGlyphBank(metadata);
            return new CompositionRules() {
                @Override
                public boolean canAdd(
                        Draft current,
                        List<AssetWorkspaceBankCompositionFile> accepted,
                        AssetWorkspaceBankCompositionFile candidate) {
                    return current.selectedFiles().size() + accepted.size() < maximum;
                }

                @Override
                public AssetCapacityState evaluate(Draft current) {
                    return capacityPolicy.evaluate(
                            AssetFamily.GLYPH_BANK,
                            current.selectedFiles().size(),
                            metadata,
                            Map.of(),
                            0L);
                }
            };
        }
        if (details.summary().assetFamily() == AssetFamily.SOUND_BANK) {
            final Map<String, Object> outputPipeline = details.outputPipeline();
            return new CompositionRules() {
                @Override
                public boolean canAdd(
                        Draft current,
                        List<AssetWorkspaceBankCompositionFile> accepted,
                        AssetWorkspaceBankCompositionFile candidate) {
                    return selectedBytes(current.selectedFiles())
                                    + selectedBytes(accepted)
                                    + candidate.size()
                            <= MAX_SOUND_BANK_BYTES;
                }

                @Override
                public AssetCapacityState evaluate(Draft current) {
                    return capacityPolicy.evaluate(
                            AssetFamily.SOUND_BANK,
                            current.selectedFiles().size(),
                            Map.of(),
                            outputPipeline,
                            selectedBytes(current.selectedFiles()));
                }
            };
        }
        return new CompositionRules() {
            @Override
            public boolean canAdd(
                    Draft current,
                    List<AssetWorkspaceBankCompositionFile> accepted,
                    AssetWorkspaceBankCompositionFile candidate) {
                return true;
            }

            @Override
            public AssetCapacityState evaluate(Draft current) {
                return capacityPolicy.evaluate(
                        AssetFamily.UNKNOWN,
                        current.selectedFiles().size(),
                        Map.of(),
                        Map.of(),
                        0L);
            }
        };
    }

    private static long selectedBytes(List<AssetWorkspaceBankCompositionFile> files) {
        return files.stream().mapToLong(AssetWorkspaceBankCompositionFile::size).sum();
    }

    private static AssetCapacityState emptyCapacity() {
        return new AssetCapacityState(0.0d, null, false, "", "");
    }

    private interface CompositionRules {
        boolean canAdd(
                Draft current,
                List<AssetWorkspaceBankCompositionFile> accepted,
                AssetWorkspaceBankCompositionFile candidate);

        AssetCapacityState evaluate(Draft current);
    }

    private record Draft(
            List<AssetWorkspaceBankCompositionFile> availableFiles,
            List<AssetWorkspaceBankCompositionFile> selectedFiles) {
        private Draft {
            availableFiles = List.copyOf(availableFiles);
            selectedFiles = List.copyOf(selectedFiles);
        }

        private Draft removeFromAvailable(List<AssetWorkspaceBankCompositionFile> files) {
            final var removed = new LinkedHashSet<>(files);
            return new Draft(
                    availableFiles.stream().filter(file -> !removed.contains(file)).toList(),
                    selectedFiles);
        }

        private Draft appendToSelected(List<AssetWorkspaceBankCompositionFile> files) {
            final List<AssetWorkspaceBankCompositionFile> next = new ArrayList<>(selectedFiles);
            next.addAll(files);
            return new Draft(availableFiles, next);
        }

        private Draft removeFromSelected(List<AssetWorkspaceBankCompositionFile> files) {
            final var removed = new LinkedHashSet<>(files);
            return new Draft(
                    availableFiles,
                    selectedFiles.stream().filter(file -> !removed.contains(file)).toList());
        }

        private Draft appendToAvailable(List<AssetWorkspaceBankCompositionFile> files) {
            final List<AssetWorkspaceBankCompositionFile> next = new ArrayList<>(availableFiles);
            next.addAll(files);
            return new Draft(next, selectedFiles);
        }
    }
}
