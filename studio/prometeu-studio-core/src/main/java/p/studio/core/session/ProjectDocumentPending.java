package p.studio.core.session;

import p.studio.core.project.ProjectSourceFileReader;
import p.studio.document.api.DocumentKey;

record ProjectDocumentPending(
        DocumentKey key,
        ProjectSourceFileReader.LocalSource baseline,
        ProjectSourceFileReader.Publication publication) {}
