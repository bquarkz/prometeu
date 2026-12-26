package p.studio.language.api;

public record SignatureHelpRange(int startUtf16, int endUtf16) {
    public SignatureHelpRange {
        if (startUtf16 < 0 || endUtf16 < startUtf16)
            throw new IllegalArgumentException("invalid call range");
    }
}
