package p.packer.messages;

public record ApplyPaletteOverhaulingResponse(
        boolean success,
        String errorMessage) {
}
