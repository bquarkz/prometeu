package p.studio.core.session;

import p.studio.api.session.ProjectDocuments;
import p.studio.core.project.ProjectSourceFileReader;

record ProjectResourceTarget(
        ProjectDocuments.WorkspaceFileEdit edit,
        ProjectSourceFileReader.LocalSource baseline,
        String updatedEditor,
        String expectedDisk,
        ProjectDocumentBinding binding,
        ProjectDocuments.Document before) {}
