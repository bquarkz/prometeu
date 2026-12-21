package p.studio.document.api;

public record DocumentSnapshot(
        DocumentKey key,
        String text,
        long revision,
        boolean dirty,
        boolean readOnly,
        boolean unavailable,
        boolean conflict,
        String externalText,
        boolean conversionRequired,
        boolean uncertain,
        boolean closed,
        String recoveryError,
        String baseText) {}
