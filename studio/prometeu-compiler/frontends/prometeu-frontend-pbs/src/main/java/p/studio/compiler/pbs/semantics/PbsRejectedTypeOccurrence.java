package p.studio.compiler.pbs.semantics;

import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;

/** Identity of a type occurrence already rejected by nominal validation. */
public record PbsRejectedTypeOccurrence(FileId fileId, long start, long end) {
    public static PbsRejectedTypeOccurrence of(Span span) {
        if (span == null || span.isNone() || span.length() <= 0) return null;
        return new PbsRejectedTypeOccurrence(span.getFileId(), span.getStart(), span.getEnd());
    }

    public static Set<PbsRejectedTypeOccurrence> from(DiagnosticSink diagnostics) {
        return diagnostics.stream()
                .filter(d -> d.getCode().equals("E_SEM_UNRESOLVED_TYPE"))
                .map(d -> of(d.getSpan()))
                .filter(Objects::nonNull)
                .collect(Collectors.toUnmodifiableSet());
    }
}
