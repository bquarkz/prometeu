package p.studio.document.impl;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import p.studio.document.api.DocumentKey;

final class RecoveryStoreState {
    long revision;
    byte[] layout;
    Map<DocumentKey, RecoveryStoreEntry> entries = new HashMap<>();
    Map<UUID, byte[]> fileIntents = new HashMap<>();
    byte[] legacyMarker;
    Long resourceNamespace;
    long resourceSequence;
}
