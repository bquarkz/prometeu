package p.packer.messages;

public record ApplyBankCompositionResponse(
        boolean success,
        String errorMessage) {
}
