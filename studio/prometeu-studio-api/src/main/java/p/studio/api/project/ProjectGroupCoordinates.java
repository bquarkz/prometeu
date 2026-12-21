package p.studio.api.project;

import java.util.List;
import java.util.Objects;

/** Semantic owner and path of a frontend organization group. */
public record ProjectGroupCoordinates(String owner, List<String> segments) {
    public ProjectGroupCoordinates {
        Objects.requireNonNull(owner);
        segments = List.copyOf(segments);
    }
}
