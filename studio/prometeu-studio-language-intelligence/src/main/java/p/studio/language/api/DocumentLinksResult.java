package p.studio.language.api;

import java.util.List;
import java.util.Objects;

public record DocumentLinksResult(DeclarationStatus status, List<DocumentLink> links) {
    public DocumentLinksResult {
        Objects.requireNonNull(status);
        links = List.copyOf(links);
    }
}
