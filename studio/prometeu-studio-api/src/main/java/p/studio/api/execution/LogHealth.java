package p.studio.api.execution;

import java.math.BigInteger;

public record LogHealth(
        BigInteger filtered,
        BigInteger rejectedPayload,
        BigInteger quota,
        BigInteger eviction,
        BigInteger transport,
        long localEviction,
        boolean gap,
        boolean overflow,
        Tail tail,
        BigInteger finalWatermark,
        BigInteger admittedCursor) {
    public enum Tail {
        OPEN,
        COMPLETE,
        KNOWN_LOSS,
        UNKNOWN_TAIL
    }

    public static final LogHealth EMPTY =
            new LogHealth(
                    BigInteger.ZERO,
                    BigInteger.ZERO,
                    BigInteger.ZERO,
                    BigInteger.ZERO,
                    BigInteger.ZERO,
                    0,
                    false,
                    false,
                    Tail.OPEN,
                    null,
                    null);

    public LogHealth withLocalEviction(long local) {
        return new LogHealth(
                filtered,
                rejectedPayload,
                quota,
                eviction,
                transport,
                local,
                gap,
                overflow,
                tail,
                finalWatermark,
                admittedCursor);
    }
}
