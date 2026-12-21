package p.studio.core.session;

import p.studio.api.session.ProjectDocuments;
import p.studio.core.project.ProjectSourceFileReader;

final class ProjectOpenMoveUndo implements ProjectDocuments.FileUndo {
    final ProjectFileMove owner;
    final ProjectDocumentBinding binding;
    final int revision;
    final ProjectSourceFileReader.LocalSource moved;
    final ProjectSourceFileReader.DeletionSource original;
    boolean used;

    ProjectOpenMoveUndo(
            ProjectFileMove owner,
            ProjectDocumentBinding binding,
            int revision,
            ProjectSourceFileReader.LocalSource moved,
            ProjectSourceFileReader.DeletionSource original) {
        this.owner = owner;
        this.binding = binding;
        this.revision = revision;
        this.moved = moved;
        this.original = original;
    }
}
