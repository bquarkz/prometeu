package p.studio.document.api;

import java.nio.file.Path;

/** Complete recovery state; byte arrays are copied at the boundary. */
public record Draft(
        String text,
        byte[] base,
        byte[] pending,
        byte[] receipt,
        String baseFileKey,
        Path copyDestination) {
    public Draft(String text, byte[] base, byte[] pending, byte[] receipt) {
        this(text, base, pending, receipt, null, null);
    }

    public Draft(String text, byte[] base, byte[] pending, byte[] receipt, String baseFileKey) {
        this(text, base, pending, receipt, baseFileKey, null);
    }

    public Draft {
        base = base.clone();
        pending = pending == null ? null : pending.clone();
        receipt = receipt == null ? null : receipt.clone();
        if ((pending == null) != (receipt == null) || (copyDestination != null && pending == null))
            throw new IllegalArgumentException("Incomplete publication intent");
    }

    @Override
    public byte[] base() {
        return base.clone();
    }

    @Override
    public byte[] pending() {
        return pending == null ? null : pending.clone();
    }

    @Override
    public byte[] receipt() {
        return receipt == null ? null : receipt.clone();
    }
}
