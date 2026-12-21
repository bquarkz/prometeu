package p.studio.ui.javafx.code;

import java.util.Objects;
import java.util.Optional;
import p.studio.api.project.SourceRevision;
import p.studio.api.session.ProjectDocuments;

final class CodeNavigationHistory {
    private CodeNavigationHistory() {}

    static boolean accepts(
            ProjectDocuments.Document saved,
            ProjectDocuments.Document current,
            Optional<SourceRevision> savedVersion,
            Optional<SourceRevision> currentVersion) {
        if (saved == null) return false;
        if (saved.equals(current))
            return savedVersion.isEmpty() || savedVersion.equals(currentVersion);
        if (saved.dirty()
                || saved.path() == null
                || savedVersion.isEmpty()
                || !savedVersion.equals(currentVersion)) return false;
        return current == null
                || !current.dirty() && !Objects.equals(saved.binding(), current.binding());
    }
}
