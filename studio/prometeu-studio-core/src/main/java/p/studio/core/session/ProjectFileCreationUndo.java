package p.studio.core.session;

import p.studio.api.session.ProjectDocuments;
import p.studio.core.project.ProjectSourceFileReader;

final class ProjectFileCreationUndo implements ProjectDocuments.FileUndo {
    final ProjectFileCreation owner;
    final String path;
    final String id;
    final ProjectSourceFileReader.Creation creation;
    boolean used;

    ProjectFileCreationUndo(
            ProjectFileCreation owner,
            String path,
            String id,
            ProjectSourceFileReader.Creation creation) {
        this.owner = owner;
        this.path = path;
        this.id = id;
        this.creation = creation;
    }
}
