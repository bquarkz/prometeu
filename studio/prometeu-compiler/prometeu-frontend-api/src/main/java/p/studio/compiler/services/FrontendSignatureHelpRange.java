package p.studio.compiler.services;

public record FrontendSignatureHelpRange(int startUtf16, int endUtf16) {
    public FrontendSignatureHelpRange {
        if (startUtf16 < 0 || endUtf16 < startUtf16)
            throw new IllegalArgumentException("invalid call range");
    }
}
