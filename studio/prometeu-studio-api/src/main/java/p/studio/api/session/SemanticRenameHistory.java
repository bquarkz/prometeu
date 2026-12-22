package p.studio.api.session;

import java.util.List;
import java.util.Objects;
import p.studio.api.session.ProjectDocuments.Document;

/** Exact open-editor revisions and stable session command identity for a history gesture. */
public record SemanticRenameHistory(String commandId, List<Document> documents) {
    public SemanticRenameHistory {
        Objects.requireNonNull(commandId);
        documents = List.copyOf(documents);
    }
}
