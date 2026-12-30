package p.studio.core.session;

import java.io.IOException;
import java.util.Optional;
import p.studio.document.api.DocumentKey;
import p.studio.document.api.DocumentPublisher;
import p.studio.document.api.Publication;
import p.studio.document.api.PublicationJournal;
import p.vfs.api.VfsEntry;

/** Routes a single project document identity to its appropriate publisher. */
final class ProjectRoutedDocumentPublisher implements DocumentPublisher {
    private final DocumentPublisher sources;
    private final DocumentPublisher scenes;

    ProjectRoutedDocumentPublisher(DocumentPublisher sources, DocumentPublisher scenes) {
        this.sources = sources;
        this.scenes = scenes;
    }

    private DocumentPublisher publisher(DocumentKey key) {
        return ProjectSceneDocumentPublisher.handles(key.path()) ? scenes : sources;
    }

    @Override
    public byte[] prepare(DocumentKey key, VfsEntry expected, byte[] base, byte[] bytes)
            throws IOException {
        return publisher(key).prepare(key, expected, base, bytes);
    }

    @Override
    public Publication publish(
            DocumentKey key,
            VfsEntry expected,
            byte[] base,
            byte[] bytes,
            byte[] receipt,
            PublicationJournal journal)
            throws IOException {
        return publisher(key).publish(key, expected, base, bytes, receipt, journal);
    }

    @Override
    public Publication reconcile(DocumentKey key, byte[] receipt) throws IOException {
        return publisher(key).reconcile(key, receipt);
    }

    @Override
    public byte[] prepareCopy(DocumentKey source, DocumentKey destination, byte[] bytes)
            throws IOException {
        if (publisher(source) != sources || publisher(destination) != sources)
            throw new IOException("Scene copy is unavailable");
        return sources.prepareCopy(source, destination, bytes);
    }

    @Override
    public Publication copy(
            DocumentKey source,
            DocumentKey destination,
            byte[] bytes,
            byte[] receipt,
            PublicationJournal journal)
            throws IOException {
        if (publisher(source) != sources || publisher(destination) != sources)
            throw new IOException("Scene copy is unavailable");
        return sources.copy(source, destination, bytes, receipt, journal);
    }

    @Override
    public Optional<String> verifiedCopyIdentity(
            DocumentKey source, DocumentKey destination, byte[] receipt) throws IOException {
        if (publisher(source) != sources || publisher(destination) != sources)
            return Optional.empty();
        return sources.verifiedCopyIdentity(source, destination, receipt);
    }

    @Override
    public void forgetCopy(DocumentKey source, DocumentKey destination, byte[] receipt) {
        if (publisher(source) == sources && publisher(destination) == sources)
            sources.forgetCopy(source, destination, receipt);
    }

    @Override
    public Publication reconcileCopy(DocumentKey source, DocumentKey destination, byte[] receipt)
            throws IOException {
        if (publisher(source) != sources || publisher(destination) != sources)
            throw new IOException("Scene copy is unavailable");
        return sources.reconcileCopy(source, destination, receipt);
    }
}
