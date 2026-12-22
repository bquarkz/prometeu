package p.studio.core.session;

import p.studio.api.session.ProjectDocuments;

record ProjectRenamePublication(
        ProjectDocuments.WorkspaceEditResult result, ProjectRenameCommand command) {}
