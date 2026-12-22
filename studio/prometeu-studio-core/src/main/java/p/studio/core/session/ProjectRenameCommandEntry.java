package p.studio.core.session;

import p.studio.api.session.ProjectDocuments;
import p.studio.core.project.ProjectSourceFileReader;

record ProjectRenameCommandEntry(
        String path,
        ProjectSourceFileReader.LocalSource beforeFile,
        ProjectSourceFileReader.LocalSource afterFile,
        ProjectDocuments.Editor editor,
        ProjectDocuments.Document beforeDocument,
        ProjectDocuments.Document afterDocument) {}
