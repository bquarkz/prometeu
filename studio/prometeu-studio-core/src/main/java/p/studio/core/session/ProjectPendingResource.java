package p.studio.core.session;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import p.studio.document.api.DocumentKey;
import p.studio.document.api.ResourceDocumentAdoption;
import p.studio.document.api.TextDocument;

record ProjectPendingResource(
        UUID id,
        byte[] description,
        Map<DocumentKey, TextDocument> documents,
        Map<DocumentKey, ResourceDocumentAdoption> adoptions,
        AtomicBoolean applied) {}
