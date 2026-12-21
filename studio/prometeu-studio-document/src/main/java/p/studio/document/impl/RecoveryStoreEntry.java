package p.studio.document.impl;

import java.util.UUID;

final class RecoveryStoreEntry {
    UUID incarnation;
    UUID blob;

    RecoveryStoreEntry(UUID incarnation, UUID blob) {
        this.incarnation = incarnation;
        this.blob = blob;
    }
}
