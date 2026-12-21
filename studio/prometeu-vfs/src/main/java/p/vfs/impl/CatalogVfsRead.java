package p.vfs.impl;

import java.util.Objects;
import p.vfs.api.VfsEntry;

/** Immutable content and the entry revision observed in the same catalogue operation. */
public record CatalogVfsRead(byte[] bytes, VfsEntry entry) {
    public CatalogVfsRead {
        bytes = Objects.requireNonNull(bytes).clone();
        Objects.requireNonNull(entry);
    }

    @Override
    public byte[] bytes() {
        return bytes.clone();
    }
}
