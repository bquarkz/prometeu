package p.studio.core.session;

import java.util.UUID;
import p.studio.api.project.ProjectSourceReader;
import p.studio.core.project.ProjectSourceFileReader;
import p.studio.document.api.DocumentKey;

record ProjectPendingMove(
        ProjectSourceReader.Snapshot before,
        ProjectSourceFileReader.LocalSource moved,
        ProjectSourceFileReader.DeletionSource original,
        ProjectDocumentBinding binding,
        DocumentKey source,
        DocumentKey destination,
        UUID token,
        byte[] intent,
        byte[] layout,
        boolean offerUndo) {}
