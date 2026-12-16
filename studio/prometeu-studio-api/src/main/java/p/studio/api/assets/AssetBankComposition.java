package p.studio.api.assets;

import java.util.List;

public record AssetBankComposition(
        List<AssetBankFile> availableFiles,
        List<AssetBankFile> selectedFiles,
        long measuredBankSizeBytes) {
    public AssetBankComposition {
        availableFiles = List.copyOf(availableFiles);
        selectedFiles = List.copyOf(selectedFiles);
    }
}
