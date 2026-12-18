package p.studio.app.runtime;

import java.util.List;

/** Configured before launch, then verified against the runtime's effective handshake. */
public record HeadlessLimits(
        long maxFrames,
        int maxCommandBytes,
        int maxResponseBytes,
        long handshakeTimeoutMs,
        long callTimeoutMs,
        long shutdownTimeoutMs) {
    public HeadlessLimits {
        if (maxFrames < 1
                || maxCommandBytes < 4096
                || maxResponseBytes < 4096
                || handshakeTimeoutMs < 1
                || callTimeoutMs < 1
                || shutdownTimeoutMs < 1)
            throw new IllegalArgumentException("Invalid headless limits");
    }

    public static HeadlessLimits defaults() {
        return new HeadlessLimits(600, 65536, 33554432, 5000, 60000, 5000);
    }

    List<String> arguments() {
        return List.of(
                "headless",
                "--stdio",
                "--max-frames",
                Long.toString(maxFrames),
                "--max-command-bytes",
                Integer.toString(maxCommandBytes),
                "--max-response-bytes",
                Integer.toString(maxResponseBytes),
                "--handshake-timeout-ms",
                Long.toString(handshakeTimeoutMs),
                "--call-timeout-ms",
                Long.toString(callTimeoutMs),
                "--shutdown-timeout-ms",
                Long.toString(shutdownTimeoutMs));
    }
}
