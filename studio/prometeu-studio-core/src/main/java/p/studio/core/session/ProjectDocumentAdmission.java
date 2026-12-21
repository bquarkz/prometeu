package p.studio.core.session;

import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.ProjectDocuments;
import p.studio.document.api.TextDocument;

final class ProjectDocumentAdmission implements ProjectDocuments.Prepared {
    private final ProjectDocumentAdapter owner;
    private final ProjectSourceReader.Snapshot source;
    private final TextDocument document;
    private boolean released;

    ProjectDocumentAdmission(
            ProjectDocumentAdapter owner,
            ProjectSourceReader.Snapshot source,
            TextDocument document) {
        this.owner = owner;
        this.source = source;
        this.document = document;
    }

    ProjectDocumentAdapter owner() {
        return owner;
    }

    ProjectSourceReader.Snapshot source() {
        return source;
    }

    TextDocument document() {
        return document;
    }

    boolean released() {
        return released;
    }

    void released(boolean value) {
        released = value;
    }

    @Override
    public void close() {
        owner.releaseAdmission(this);
    }
}
