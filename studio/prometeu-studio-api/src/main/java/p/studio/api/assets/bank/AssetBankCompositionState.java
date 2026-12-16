package p.studio.api.assets.bank;

import p.studio.api.assets.AssetCapacityState;
import p.studio.api.assets.workspace.AssetWorkspaceBankCompositionFile;

import java.util.List;
import java.util.Objects;

public record AssetBankCompositionState(
        boolean editing,
        boolean dirty,
        List<AssetWorkspaceBankCompositionFile> availableFiles,
        List<AssetWorkspaceBankCompositionFile> selectedFiles,
        AssetCapacityState capacityState) {

    public AssetBankCompositionState {
        availableFiles = List.copyOf(Objects.requireNonNull(availableFiles, "availableFiles"));
        selectedFiles = List.copyOf(Objects.requireNonNull(selectedFiles, "selectedFiles"));
        capacityState = Objects.requireNonNull(capacityState, "capacityState");
    }
}
