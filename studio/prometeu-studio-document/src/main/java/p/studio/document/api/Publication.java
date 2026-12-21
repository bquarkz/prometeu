package p.studio.document.api;

import java.util.Objects;

public record Publication(PublicationStatus status) {
    public Publication {
        Objects.requireNonNull(status);
    }
}
