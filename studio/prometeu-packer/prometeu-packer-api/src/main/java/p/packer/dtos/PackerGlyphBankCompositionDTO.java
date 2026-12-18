package p.packer.dtos;

import java.util.List;

public record PackerGlyphBankCompositionDTO(
        PackerAssetSummaryDTO summary, String tileSize, List<String> selectedFiles) {
    public PackerGlyphBankCompositionDTO {
        selectedFiles = List.copyOf(selectedFiles);
    }
}
