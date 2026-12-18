package p.studio.compiler.messages;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import lombok.Builder;
import lombok.Getter;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.*;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.logs.LogAggregator;

@Builder(toBuilder = true)
@Getter
public class BuildingIssue {
    private final boolean error;
    private final String message;
    private final Throwable exception;
    private final String phase;
    private final String code;
    private final Integer fileId;
    private final Integer start;
    private final Integer end;
    private final Integer functionIndex;
    private final Integer pc;
    private final Span sourceSpan;
    @Builder.Default private final DiagnosticContext context = DiagnosticContext.unknown();
    @Builder.Default private final List<RelatedSpan> related = List.of();
    private final String templateId;
    @Builder.Default private final Map<String, String> placeholders = Map.of();

    BuildingIssue(
            boolean error,
            String message,
            Throwable exception,
            String phase,
            String code,
            Integer fileId,
            Integer start,
            Integer end,
            Integer functionIndex,
            Integer pc,
            Span sourceSpan,
            DiagnosticContext context,
            List<RelatedSpan> related,
            String templateId,
            Map<String, String> placeholders) {
        this.error = error;
        this.message = message;
        this.exception = exception;
        this.phase = phase;
        this.code = code;
        this.fileId = fileId;
        this.start = start;
        this.end = end;
        this.functionIndex = functionIndex;
        this.pc = pc;
        this.sourceSpan = sourceSpan;
        this.context = context == null ? DiagnosticContext.unknown() : context;
        this.related = List.copyOf(related);
        this.templateId = templateId;
        this.placeholders = Map.copyOf(placeholders);
    }

    BuildingIssue(
            boolean error,
            String message,
            Throwable exception,
            String phase,
            String code,
            Integer fileId,
            Integer start,
            Integer end,
            Integer functionIndex,
            Integer pc) {
        this(
                error,
                message,
                exception,
                phase,
                code,
                fileId,
                start,
                end,
                functionIndex,
                pc,
                null,
                DiagnosticContext.unknown(),
                List.of(),
                null,
                Map.of());
    }

    public Severity getSeverity() {
        return error ? Severity.Error : Severity.Warning;
    }

    public static BuildingIssue fromDiagnostic(Diagnostic diagnostic) {
        var span = diagnostic.getSpan();
        return builder()
                .error(diagnostic.getSeverity().isError())
                .code(diagnostic.getCode())
                .phase(diagnostic.getReportedPhase())
                .message(diagnostic.getMessage())
                .sourceSpan(span)
                .fileId(span.isNone() ? null : span.getFileId().getId())
                .start(span.isNone() ? null : safeInt(span.getStart()))
                .end(span.isNone() ? null : safeInt(span.getEnd()))
                .templateId(diagnostic.getTemplateId())
                .placeholders(Map.copyOf(diagnostic.getPlaceholders()))
                .related(List.copyOf(diagnostic.getRelated().asCollection()))
                .context(diagnostic.getContext())
                .build();
    }

    public Diagnostic toDiagnostic() {
        var span =
                sourceSpan != null
                        ? sourceSpan
                        : fileId == null || fileId < 0 || start == null || end == null
                                ? Span.none()
                                : new Span(new FileId(fileId), start, end);
        var diagnosticPhase =
                Arrays.stream(DiagnosticPhase.values())
                        .filter(value -> value.id().equals(phase))
                        .findFirst()
                        .orElse(DiagnosticPhase.fromCode(code));
        return new Diagnostic(
                getSeverity(),
                code,
                diagnosticPhase,
                templateId == null ? code : templateId,
                placeholders,
                message,
                span,
                related,
                context,
                phase == null ? diagnosticPhase.id() : phase);
    }

    private static int safeInt(long value) {
        return (int) Math.min(Integer.MAX_VALUE, Math.max(0, value));
    }

    public void print(LogAggregator logs) {
        final var composed = composeMessage();
        if (error) {
            if (exception != null) {
                logs.error(composed, exception);
            } else {
                logs.error(composed);
            }
        } else {
            logs.warn(composed);
        }
    }

    private String composeMessage() {
        final var sb = new StringBuilder();
        if (phase != null && !phase.isBlank()) {
            sb.append('[').append(phase).append(']').append(' ');
        }
        if (code != null && !code.isBlank()) {
            sb.append('(').append(code).append(')').append(' ');
        }
        sb.append(message == null ? "" : message);
        if (fileId != null && fileId >= 0) {
            final var safeStart = start == null ? -1 : start;
            final var safeEnd = end == null ? -1 : end;
            sb.append(" [file=")
                    .append(fileId)
                    .append(':')
                    .append(safeStart)
                    .append('-')
                    .append(safeEnd)
                    .append(']');
        }
        if (functionIndex != null && functionIndex >= 0) {
            sb.append(" [fn=").append(functionIndex).append(']');
        }
        if (pc != null && pc >= 0) {
            sb.append(" [pc=").append(pc).append(']');
        }
        return sb.toString().trim();
    }
}
