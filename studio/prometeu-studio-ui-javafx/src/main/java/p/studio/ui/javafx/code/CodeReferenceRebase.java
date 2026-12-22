package p.studio.ui.javafx.code;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Objects;
import java.util.Optional;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ProjectHighlightSource;
import p.studio.api.session.ProjectHighlightView;

/** Checks that a replacement view differs only by one admitted document. */
final class CodeReferenceRebase {
    private CodeReferenceRebase() {}

    static boolean equivalent(
            ProjectHighlightView before,
            ProjectHighlightView after,
            ProjectHighlightSource admitted,
            ProjectDocuments.Document opened) {
        if (before == null
                || after == null
                || admitted == null
                || opened == null
                || admitted.openDocument().isPresent()
                || !before.target().equals(after.target())
                || !before.targetSource().equals(after.targetSource())
                || !before.availability().equals(after.availability())
                || before.sources().size() != after.sources().size()) return false;
        var sources = new HashMap<Path, ProjectHighlightSource>();
        for (var source : after.sources())
            if (sources.put(source.path(), source) != null) return false;
        boolean found = false;
        for (var old : before.sources()) {
            var next = sources.remove(old.path());
            if (next == null) return false;
            if (!old.equals(admitted)) {
                if (!old.equals(next)) return false;
                continue;
            }
            if (found
                    || !next.openDocument().equals(Optional.of(opened))
                    || !displayText(old.text()).equals(displayText(next.text()))) return false;
            var normalized =
                    new ProjectHighlightSource(
                            next.path(),
                            old.text(),
                            next.origin(),
                            next.name(),
                            next.languageId(),
                            next.readOnly(),
                            next.moduleProject(),
                            next.modulePath(),
                            next.role(),
                            next.sourceId(),
                            next.request(),
                            next.revision(),
                            next.fileVersion(),
                            old.openDocument());
            if (!Objects.equals(old, normalized)) return false;
            found = true;
        }
        return found && sources.isEmpty();
    }

    private static String displayText(String text) {
        if (text.startsWith("\ufeff")) text = text.substring(1);
        return text.replace("\r\n", "\n").replace('\r', '\n');
    }
}
