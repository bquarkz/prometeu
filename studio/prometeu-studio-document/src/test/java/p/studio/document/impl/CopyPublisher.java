package p.studio.document.impl;

import java.io.IOException;
import java.util.*;
import p.studio.document.api.*;
import p.vfs.api.*;

final class CopyPublisher extends Publisher {
    final PublicationStatus status;
    int copies;

    CopyPublisher(MemoryVfs vfs, PublicationStatus status) {
        super(vfs);
        this.status = status;
    }

    public byte[] prepareCopy(DocumentKey key, DocumentKey destination, byte[] bytes) {
        return new byte[] {42};
    }

    public Publication copy(
            DocumentKey key,
            DocumentKey destination,
            byte[] bytes,
            byte[] receipt,
            PublicationJournal journal)
            throws IOException {
        journal.record(receipt);
        copies++;
        vfs.copies.put(destination.path(), bytes.clone());
        return new Publication(status);
    }

    public Publication reconcileCopy(DocumentKey key, DocumentKey destination, byte[] receipt) {
        return new Publication(PublicationStatus.APPLIED);
    }
}
