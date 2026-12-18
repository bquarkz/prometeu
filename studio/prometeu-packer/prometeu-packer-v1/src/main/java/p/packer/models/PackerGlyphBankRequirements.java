package p.packer.models;

public record PackerGlyphBankRequirements(int tileSize, boolean variableDimensions) {
    public PackerGlyphBankRequirements(int tileSize) {
        this(tileSize, false);
    }
}
