package p.studio.ui.javafx.code;

import java.util.*;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.Position;

public record DefinitionTarget(
        String id,
        String path,
        ProjectSourceReader.Request request,
        String text,
        Position start,
        Position end) {
    public DefinitionTarget {
        Objects.requireNonNull(id);
        Objects.requireNonNull(path);
        Objects.requireNonNull(request);
        Objects.requireNonNull(text);
        Objects.requireNonNull(start);
        Objects.requireNonNull(end);
    }
}
