package p.studio.compiler.source.diagnostics;

import java.util.Objects;
import java.util.Set;
import p.studio.compiler.source.Span;

/** Provenance and location precision are independent. An anchor never proves cause. */
public record SourceAttribution(
        String originKind, String locationKind, String role, Span span, String absenceReason) {
    public SourceAttribution {
        if (!Set.of("source", "generated", "unknown").contains(originKind)
                || !Set.of("instruction", "function", "none").contains(locationKind)
                || !Set.of("detection", "context").contains(role)) {
            throw new IllegalArgumentException("invalid source attribution kind or role");
        }
        if (span != null && span.isNone()) span = null;
        if ("none".equals(locationKind)) {
            if (span != null
                    || !Set.of(
                                    "no-emission-plan",
                                    "no-source-span",
                                    "generated-without-anchor",
                                    "unknown")
                            .contains(absenceReason))
                throw new IllegalArgumentException(
                        "missing attribution requires an absence reason");
        } else if (span == null || absenceReason != null) {
            throw new IllegalArgumentException(
                    "located attribution requires a real span and no absence reason");
        }
        if (("function".equals(locationKind) || "generated".equals(originKind))
                && span != null
                && !"context".equals(role)) {
            throw new IllegalArgumentException("function and generated anchors are context only");
        }
    }

    public static SourceAttribution source(Span span) {
        return span == null || span.isNone()
                ? unknown("no-source-span")
                : new SourceAttribution("source", "instruction", "detection", span, null);
    }

    public static SourceAttribution function(Span span) {
        return span == null || span.isNone()
                ? unknown("no-source-span")
                : new SourceAttribution("source", "function", "context", span, null);
    }

    public static SourceAttribution generated(Span anchor) {
        return anchor == null || anchor.isNone()
                ? new SourceAttribution(
                        "generated", "none", "context", null, "generated-without-anchor")
                : new SourceAttribution("generated", "instruction", "context", anchor, null);
    }

    public static SourceAttribution unknown(String reason) {
        return new SourceAttribution("unknown", "none", "detection", null, reason);
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof SourceAttribution that)) return false;
        return originKind.equals(that.originKind)
                && locationKind.equals(that.locationKind)
                && role.equals(that.role)
                && Objects.equals(absenceReason, that.absenceReason)
                && (span == null
                        ? that.span == null
                        : that.span != null
                                && span.getFileId().getId() == that.span.getFileId().getId()
                                && span.getStart() == that.span.getStart()
                                && span.getEnd() == that.span.getEnd());
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                originKind,
                locationKind,
                role,
                absenceReason,
                span == null ? null : span.getFileId().getId(),
                span == null ? null : span.getStart(),
                span == null ? null : span.getEnd());
    }
}
