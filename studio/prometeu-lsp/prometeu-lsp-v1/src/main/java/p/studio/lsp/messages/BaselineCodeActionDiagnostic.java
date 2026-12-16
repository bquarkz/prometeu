package p.studio.lsp.messages;

public record BaselineCodeActionDiagnostic(
        String code,
        int startLine,
        int startCharacter,
        int endLine,
        int endCharacter) {

    public BaselineCodeActionDiagnostic {
        code = code == null ? "" : code.trim();
        if (startLine < 0 || startCharacter < 0 || endLine < 0 || endCharacter < 0) {
            throw new IllegalArgumentException("diagnostic range coordinates must not be negative");
        }
    }
}
