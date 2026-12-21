package p.studio.core.session;

import java.util.Map;
import p.studio.api.session.ProjectDocumentRecovery;
import p.studio.document.api.TextDocument;

record ProjectRecoveryCapture(
        ProjectRecoveryAdapter owner,
        long generation,
        ProjectDocumentRecovery.Layout layout,
        Map<TextDocument, Long> revisions)
        implements ProjectDocumentRecovery.Capture {}
