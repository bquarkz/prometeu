package p.studio.compiler.backend.bytecode;

import p.studio.compiler.source.diagnostics.DiagnosticContext;
import p.studio.compiler.source.diagnostics.FailureKind;
import java.util.Map;

public class BytecodeMarshalingException extends RuntimeException {
    private final BytecodeMarshalingErrorCode code;
    private final DiagnosticContext context;

    public BytecodeMarshalingException(
            final BytecodeMarshalingErrorCode code,
            final String message) {
        this(code, message, FailureKind.UNKNOWN, Map.of());
    }

    public BytecodeMarshalingException(BytecodeMarshalingErrorCode code, String message,
                                      FailureKind kind, Map<String, Object> parameters) {
        super(message);
        this.code = code;
        this.context = new DiagnosticContext(null, null, null, kind, parameters)
                .withEnrichment(kind == FailureKind.VERIFICATION_LIMIT
                        ? p.studio.compiler.source.diagnostics.DiagnosticDescriptions.describe("compiler.verify.resource-limit", Map.of()) : Map.of());
    }

    public DiagnosticContext context() { return context; }

    public BytecodeMarshalingErrorCode code() {
        return code;
    }
}

