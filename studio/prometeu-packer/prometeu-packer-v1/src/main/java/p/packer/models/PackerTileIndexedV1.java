package p.packer.models;

public record PackerTileIndexedV1(
        int width,
        int height,
        byte[] paletteIndices) {
}