package p.studio.core.session;

import p.studio.api.session.ProjectDocuments;
import p.studio.core.project.ProjectSourceFileReader;

final class ProjectFileDeletionUndo implements ProjectDocuments.FileUndo {
    final ProjectFileDeletion owner;
    final ProjectSourceFileReader.DeletionSource source;
    boolean used;

    ProjectFileDeletionUndo(
            ProjectFileDeletion owner, ProjectSourceFileReader.DeletionSource source) {
        this.owner = owner;
        this.source = source;
    }
}
