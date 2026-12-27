package p.studio.core.execution;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import p.studio.api.execution.*;

/** Resolves immutable consumed input on the service thread, never the FX thread. */
final class ExecutionExcerpts {
    private ExecutionExcerpts() {}

    static ExecutionDiagnostic resolve(RuntimeDiagnostic fault, ExecutionSources capture) {
        return resolve(fault, capture, false);
    }

    static ExecutionDiagnostic resolveDebug(RuntimeDiagnostic fault, ExecutionSources capture) {
        return resolve(fault, capture, true);
    }

    private static ExecutionDiagnostic resolve(
            RuntimeDiagnostic fault, ExecutionSources capture, boolean includeSource) {
        var unavailable =
                new ExecutionDiagnostic.Excerpt(
                        capture.buildId(), "", "", "", 0, 0, "", false, "no-span");
        if (fault.span() == null) return new ExecutionDiagnostic(fault, unavailable);
        String reason = "program-not-confirmed";
        if (!capture.programSha256().isEmpty()
                && capture.programSha256().equals(fault.programSha256())) {
            var source =
                    fault.span().fileId() > Integer.MAX_VALUE
                            ? null
                            : capture.sources().get((int) fault.span().fileId());
            reason = "source-not-captured";
            if (source != null) {
                reason = "invalid-span";
                byte[] bytes = source.text().getBytes(StandardCharsets.UTF_8);
                if (fault.span().end() <= bytes.length) {
                    try {
                        String prefix = decode(bytes, 0, (int) fault.span().start());
                        decode(
                                bytes,
                                (int) fault.span().start(),
                                (int) (fault.span().end() - fault.span().start()));
                        String text = source.text();
                        if (text.startsWith("\ufeff")) {
                            text = text.substring(1);
                            if (!prefix.isEmpty()) prefix = prefix.substring(1);
                        }
                        text = normalizeLines(text);
                        prefix = normalizeLines(prefix);
                        int focus = prefix.length();
                        int line = 1 + (int) prefix.chars().filter(c -> c == '\n').count();
                        int column = focus - prefix.lastIndexOf('\n');
                        int lo = focus;
                        for (int i = 0; i < 4 && lo > 0; i++) {
                            int newline = text.lastIndexOf('\n', lo - 1);
                            lo = newline < 0 ? 0 : newline;
                        }
                        if (lo > 0 && text.charAt(lo) == '\n') lo++;
                        int hi = focus;
                        for (int i = 0; i < 4 && hi < text.length(); i++) {
                            int newline = text.indexOf('\n', hi);
                            hi = newline < 0 ? text.length() : newline + 1;
                        }
                        int boundedLo = Math.max(lo, focus - 1024),
                                boundedHi = Math.min(hi, focus + 3072);
                        if (boundedLo > 0
                                && boundedLo < text.length()
                                && Character.isLowSurrogate(text.charAt(boundedLo))) boundedLo--;
                        if (boundedHi < text.length()
                                && boundedHi > 0
                                && Character.isLowSurrogate(text.charAt(boundedHi))) boundedHi--;
                        String excerpt = text.substring(boundedLo, boundedHi);
                        while (excerpt.getBytes(StandardCharsets.UTF_8).length > 8192)
                            excerpt =
                                    excerpt.substring(
                                            0, excerpt.offsetByCodePoints(excerpt.length(), -1));
                        boolean truncated =
                                boundedLo != lo
                                        || boundedHi != hi
                                        || excerpt.length() != boundedHi - boundedLo;
                        return new ExecutionDiagnostic(
                                fault,
                                new ExecutionDiagnostic.Excerpt(
                                        capture.buildId(),
                                        source.logicalPath(),
                                        source.kind(),
                                        source.sha256(),
                                        line,
                                        column,
                                        excerpt,
                                        truncated,
                                        "available",
                                        includeSource ? source : null));
                    } catch (CharacterCodingException invalidBoundary) {
                        /* Do not fabricate a location. */
                    }
                }
            }
        }
        return new ExecutionDiagnostic(
                fault,
                new ExecutionDiagnostic.Excerpt(
                        capture.buildId(), "", "", "", 0, 0, "", false, reason));
    }

    private static String normalizeLines(String text) {
        return text.replace("\r\n", "\n").replace('\r', '\n');
    }

    private static String decode(byte[] bytes, int offset, int count)
            throws CharacterCodingException {
        return StandardCharsets.UTF_8
                .newDecoder()
                .decode(ByteBuffer.wrap(bytes, offset, count))
                .toString();
    }
}
