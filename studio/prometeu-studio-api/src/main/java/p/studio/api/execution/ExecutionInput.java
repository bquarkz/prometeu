package p.studio.api.execution;

/** Canonical pad/touch snapshot. Bits 0..11 are pad, bit 12 is touch. */
public record ExecutionInput(int buttons, int touchX, int touchY) {
    public static final ExecutionInput NEUTRAL = new ExecutionInput(0, 0, 0);

    public ExecutionInput {
        if ((buttons & ~0x1fff) != 0) throw new IllegalArgumentException("Unknown input bits");
    }
}
