package p.studio.ui.javafx.code;

import java.util.Optional;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.project.SourceRevision;

@FunctionalInterface
interface CodeNavigationVersionLookup {
    Optional<SourceRevision> lookup(ProjectSourceReader.Request request, String id, String path);
}
