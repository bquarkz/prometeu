package p.studio.document.api;

import java.util.Set;

/** A layout and its discarded drafts committed as one recovery state. */
public record RecoveryLayout(long revision, byte[] layout, Set<DocumentKey> discarded) {
    public RecoveryLayout {
        if (revision < 0) throw new IllegalArgumentException("Negative revision");
        layout = layout.clone();
        discarded = Set.copyOf(discarded);
    }

    @Override
    public byte[] layout() {
        return layout.clone();
    }
}
