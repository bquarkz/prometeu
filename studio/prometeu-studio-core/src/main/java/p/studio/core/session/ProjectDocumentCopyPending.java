package p.studio.core.session;

import p.studio.core.project.ProjectSourceFileReader;
import p.studio.document.api.DocumentKey;

record ProjectDocumentCopyPending(
        DocumentKey source,
        DocumentKey destination,
        ProjectSourceFileReader.Publication publication) {}
