package p.studio.core.session;

import p.studio.api.session.ProjectDocuments;
import p.studio.core.project.ProjectSourceFileReader;

final class ProjectFileMoveUndo implements ProjectDocuments.FileUndo {
    final ProjectFileMove owner;
    final ProjectSourceFileReader.LocalSource moved;
    final ProjectSourceFileReader.DeletionSource original;
    boolean used;

    ProjectFileMoveUndo(
            ProjectFileMove owner,
            ProjectSourceFileReader.LocalSource moved,
            ProjectSourceFileReader.DeletionSource original) {
        this.owner = owner;
        this.moved = moved;
        this.original = original;
    }
}
