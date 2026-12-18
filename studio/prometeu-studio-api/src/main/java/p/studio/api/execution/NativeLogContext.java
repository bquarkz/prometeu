package p.studio.api.execution;

import java.math.BigInteger;
import java.util.Set;

/** Runtime envelope. Timestamp is elapsed monotonic time from this producer. */
public record NativeLogContext(
        String sessionId,
        String source,
        BigInteger logEpoch,
        BigInteger sequence,
        BigInteger timestampMs,
        BigInteger frame,
        String appId) {
    public NativeLogContext {
        if (sessionId.isBlank()
                || sessionId.length() > 256
                || !Set.of("pos", "hub", "vm", "fs", "app").contains(source)
                || source.equals("app") != (appId != null))
            throw new IllegalArgumentException("Invalid native log source");
        uint64(logEpoch);
        uint64(sequence);
        uint64(timestampMs);
        if (frame != null) uint64(frame);
        if (appId != null
                && !appId.matches(
                        "[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"))
            throw new IllegalArgumentException("Invalid log application ID");
    }

    private static void uint64(BigInteger number) {
        if (number == null || number.signum() < 0 || number.bitLength() > 64)
            throw new IllegalArgumentException("Invalid native log counter");
    }

    public Identity identity() {
        return new Identity(sessionId, logEpoch, sequence);
    }

    public record Identity(String sessionId, BigInteger logEpoch, BigInteger sequence) {}
}
