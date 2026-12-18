package p.studio.api.execution;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;
import p.studio.api.values.ValueMaps;

/** Machine facts of a single authenticated Play execution, independent of JavaFX. */
public record RuntimeDiagnostic(
        String runId,
        String programSha256,
        String kind,
        String message,
        Long pc,
        Long code,
        Long opcode,
        Span span,
        boolean truncated,
        Map<String, Object> facts) {
    public static RuntimeDiagnostic failure(String runId, String kind, String message) {
        byte[] bytes = message.getBytes(StandardCharsets.UTF_8);
        boolean truncated = bytes.length > 8192;
        if (truncated) {
            int end = 8192;
            while ((bytes[end] & 0xc0) == 0x80) end--;
            message = new String(bytes, 0, end, StandardCharsets.UTF_8);
        }
        return new RuntimeDiagnostic(
                runId, "", kind, message, null, null, null, null, truncated, Map.of());
    }

    public record Span(long fileId, long start, long end) {
        public Span {
            if (fileId < 0
                    || fileId > 0xffff_ffffL
                    || start < 0
                    || end < start
                    || end > 0xffff_ffffL)
                throw new IllegalArgumentException("Invalid source span");
        }
    }

    public RuntimeDiagnostic {
        Objects.requireNonNull(runId);
        Objects.requireNonNull(programSha256);
        Objects.requireNonNull(kind);
        Objects.requireNonNull(message);
        if (!runId.matches("[0-9a-f]{32}")
                || (!programSha256.isEmpty() && !programSha256.matches("[0-9a-f]{64}")))
            throw new IllegalArgumentException("Invalid execution identity");
        if (pc != null && (pc < 0 || pc > 0xffff_ffffL))
            throw new IllegalArgumentException("Invalid PC");
        facts = ValueMaps.object(facts == null ? Map.of() : facts);
    }
}
