package p.studio.document.impl;

import java.io.IOException;
import java.util.*;
import p.studio.document.api.*;
import p.vfs.api.*;

class Publisher implements DocumentPublisher {
    final MemoryVfs vfs;
    int writes;

    Publisher(MemoryVfs vfs) {
        this.vfs = vfs;
    }

    public byte[] prepare(DocumentKey key, VfsEntry expected, byte[] base, byte[] bytes) {
        return new byte[] {1};
    }

    public Publication publish(
            DocumentKey key,
            VfsEntry expected,
            byte[] base,
            byte[] bytes,
            byte[] receipt,
            PublicationJournal journal)
            throws IOException {
        journal.record(receipt);
        writes++;
        vfs.bytes = bytes.clone();
        vfs.revision++;
        return new Publication(PublicationStatus.APPLIED);
    }

    public Publication reconcile(DocumentKey key, byte[] receipt) {
        return new Publication(PublicationStatus.FAILED);
    }
}
