package p.studio.api.assets.palette;

import java.util.List;
import java.util.Objects;
import p.studio.api.assets.workspace.AssetWorkspaceBankCompositionFile;

public record AssetPaletteState(
        boolean editing,
        boolean dirty,
        List<AssetWorkspaceBankCompositionFile> previewTileFiles,
        List<AssetWorkspaceBankCompositionFile> allFiles,
        List<AssetWorkspaceBankCompositionFile> availableFiles,
        List<AssetWorkspaceBankCompositionFile> selectedFiles,
        AssetWorkspaceBankCompositionFile previewTileFile,
        AssetWorkspaceBankCompositionFile previewPaletteFile,
        int renderableFileCount) {

    public AssetPaletteState {
        previewTileFiles =
                List.copyOf(Objects.requireNonNull(previewTileFiles, "previewTileFiles"));
        allFiles = List.copyOf(Objects.requireNonNull(allFiles, "allFiles"));
        availableFiles = List.copyOf(Objects.requireNonNull(availableFiles, "availableFiles"));
        selectedFiles = List.copyOf(Objects.requireNonNull(selectedFiles, "selectedFiles"));
    }
}
